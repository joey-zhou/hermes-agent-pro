package io.github.joeyzhou.hermes.ledger;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.github.joeyzhou.hermes.audit.AuditEventRecord;
import io.github.joeyzhou.hermes.audit.AuditService;
import io.github.joeyzhou.hermes.auth.AuthContextService;
import io.github.joeyzhou.hermes.auth.Role;
import io.github.joeyzhou.hermes.auth.UserContext;
import io.github.joeyzhou.hermes.common.ApiException;
import io.github.joeyzhou.hermes.common.SecretCrypto;
import io.github.joeyzhou.hermes.ledger.entity.HmsUsageLedger;
import io.github.joeyzhou.hermes.ledger.entity.HmsVirtualKey;
import io.github.joeyzhou.hermes.ledger.mapper.HmsUsageLedgerMapper;
import io.github.joeyzhou.hermes.ledger.mapper.HmsVirtualKeyMapper;
import io.github.joeyzhou.hermes.runtime.VirtualKeyProvisioner;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 虚拟代理密钥签发、原子预算熔断与费用账本服务。
 */
@Service
public class BudgetService implements VirtualKeyProvisioner {

    private static final Logger log = LoggerFactory.getLogger(BudgetService.class);
    private static final DateTimeFormatter DAY_FMT = DateTimeFormatter.BASIC_ISO_DATE;
    private static final DateTimeFormatter MONTH_FMT = DateTimeFormatter.ofPattern("yyyyMM");
    private static final long DAILY_TTL_SECONDS = Duration.ofDays(2).toSeconds();
    private static final long MONTHLY_TTL_SECONDS = Duration.ofDays(35).toSeconds();

    private final HmsVirtualKeyMapper virtualKeyMapper;
    private final HmsUsageLedgerMapper usageLedgerMapper;
    private final BudgetCounterStore counterStore;
    private final ModelPricingCatalog pricingCatalog;
    private final SecretCrypto secretCrypto;
    private final AuthContextService authContextService;
    private final AuditService auditService;
    private final Clock clock;

    @Autowired
    public BudgetService(
            HmsVirtualKeyMapper virtualKeyMapper,
            HmsUsageLedgerMapper usageLedgerMapper,
            BudgetCounterStore counterStore,
            ModelPricingCatalog pricingCatalog,
            SecretCrypto secretCrypto,
            AuthContextService authContextService,
            AuditService auditService
    ) {
        this(virtualKeyMapper, usageLedgerMapper, counterStore, pricingCatalog,
                secretCrypto, authContextService, auditService, Clock.systemUTC());
    }

    BudgetService(
            HmsVirtualKeyMapper virtualKeyMapper,
            HmsUsageLedgerMapper usageLedgerMapper,
            BudgetCounterStore counterStore,
            ModelPricingCatalog pricingCatalog,
            SecretCrypto secretCrypto,
            AuthContextService authContextService,
            AuditService auditService,
            Clock clock
    ) {
        this.virtualKeyMapper = virtualKeyMapper;
        this.usageLedgerMapper = usageLedgerMapper;
        this.counterStore = counterStore;
        this.pricingCatalog = pricingCatalog;
        this.secretCrypto = secretCrypto;
        this.authContextService = authContextService;
        this.auditService = auditService;
        this.clock = clock;
    }

    @Override
    public ProvisionedVirtualKey ensureProfileKey(
            String tenantId,
            String deptId,
            Long profileId,
            String profileCode,
            BigDecimal dailyBudgetUsd,
            BigDecimal monthlyBudgetUsd
    ) {
        HmsVirtualKey existing = virtualKeyMapper.selectOne(new LambdaQueryWrapper<HmsVirtualKey>()
                .eq(HmsVirtualKey::getProfileId, profileId)
                .eq(HmsVirtualKey::getStatus, "ACTIVE")
                .last("LIMIT 1"));
        if (existing != null) {
            return new ProvisionedVirtualKey(
                    existing.getId(), existing.getKeyPrefix(), secretCrypto.decrypt(existing.getKeyCipher()));
        }

        String rawKey = secretCrypto.generateRandomToken("hms_vk_", 20);
        BigDecimal dailyUsd = dailyBudgetUsd != null ? dailyBudgetUsd : new BigDecimal("10.000000");
        BigDecimal monthlyUsd = monthlyBudgetUsd != null ? monthlyBudgetUsd : new BigDecimal("200.000000");

        HmsVirtualKey entity = new HmsVirtualKey();
        entity.setTenantId(tenantId);
        entity.setDeptId(deptId);
        entity.setProfileId(profileId);
        entity.setKeyName(profileCode + "-proxy-key");
        entity.setKeyPrefix(rawKey.substring(0, 14) + "...");
        entity.setKeyHash(secretCrypto.sha256Hex(rawKey));
        entity.setKeyCipher(secretCrypto.encrypt(rawKey));
        entity.setDailyBudgetUsd(dailyUsd.setScale(6, RoundingMode.HALF_UP));
        entity.setMonthlyBudgetUsd(monthlyUsd.setScale(6, RoundingMode.HALF_UP));
        entity.setDailyBudgetCny(pricingCatalog.toCny(dailyUsd));
        entity.setMonthlyBudgetCny(pricingCatalog.toCny(monthlyUsd));
        entity.setSoftAlertRatio(new BigDecimal("0.8000"));
        entity.setCurrency("USD");
        entity.setStatus("ACTIVE");
        entity.setCreatedAt(LocalDateTime.now());
        entity.setUpdatedAt(LocalDateTime.now());
        virtualKeyMapper.insert(entity);

        return new ProvisionedVirtualKey(entity.getId(), entity.getKeyPrefix(), rawKey);
    }

    @Override
    public String resolvePlainKeyForProfile(Long profileId) {
        HmsVirtualKey existing = virtualKeyMapper.selectOne(new LambdaQueryWrapper<HmsVirtualKey>()
                .eq(HmsVirtualKey::getProfileId, profileId)
                .eq(HmsVirtualKey::getStatus, "ACTIVE")
                .last("LIMIT 1"));
        return existing == null ? null : secretCrypto.decrypt(existing.getKeyCipher());
    }

    public HmsVirtualKey authenticateVirtualKey(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            throw ApiException.unauthorized("缺少受限代理 Virtual Key");
        }
        String hash = secretCrypto.sha256Hex(rawKey.trim());
        HmsVirtualKey key = virtualKeyMapper.selectOne(new LambdaQueryWrapper<HmsVirtualKey>()
                .eq(HmsVirtualKey::getKeyHash, hash));
        if (key == null || !"ACTIVE".equalsIgnoreCase(key.getStatus())) {
            throw ApiException.unauthorized("无效或已吊销的 Virtual Key");
        }
        return key;
    }

    public BudgetReservation preCheckAndReserve(HmsVirtualKey key, String model, int estimatedInputTokens) {
        BigDecimal reserveUsd = pricingCatalog.estimatePreFlightReserveUsd(model, estimatedInputTokens);
        long reserveMicro = Math.max(1L, ModelPricingCatalog.toMicroUsd(reserveUsd));
        long dailyLimitMicro = ModelPricingCatalog.toMicroUsd(key.getDailyBudgetUsd());
        long monthlyLimitMicro = ModelPricingCatalog.toMicroUsd(key.getMonthlyBudgetUsd());

        String dailyKey = dailyKey(key.getTenantId(), key.getDeptId());
        String monthlyKey = monthlyKey(key.getTenantId(), key.getDeptId());
        BudgetCounterStore.ReservationResult result = counterStore.tryReserve(
                dailyKey, monthlyKey, reserveMicro, dailyLimitMicro, monthlyLimitMicro,
                DAILY_TTL_SECONDS, MONTHLY_TTL_SECONDS
        );

        if (!result.allowed()) {
            BigDecimal spentUsd = "MONTHLY".equals(result.rejectedScope())
                    ? ModelPricingCatalog.fromMicroUsd(result.monthlySpentMicroUsd())
                    : ModelPricingCatalog.fromMicroUsd(result.dailySpentMicroUsd());
            BigDecimal limitUsd = "MONTHLY".equals(result.rejectedScope())
                    ? key.getMonthlyBudgetUsd() : key.getDailyBudgetUsd();
            String msg = String.format(
                    "部门 %s 已达%s预算上限（$%s / $%s）",
                    key.getDeptId(),
                    "MONTHLY".equals(result.rejectedScope()) ? "月" : "日",
                    spentUsd.toPlainString(),
                    limitUsd.toPlainString()
            );
            log.warn("Budget circuit breaker triggered tenant={} dept={} scope={} spent={} limit={}",
                    key.getTenantId(), key.getDeptId(), result.rejectedScope(), spentUsd, limitUsd);
            if (auditService != null) {
                auditService.record(new AuditEventRecord(
                        key.getTenantId(), key.getDeptId(), null, key.getProfileId(),
                        "BUDGET_EXCEEDED", model, 0, 0, 0,
                        BigDecimal.ZERO, BigDecimal.ZERO, "BLOCK", null, 429, 0L,
                        msg, null
                ));
            }
            throw ApiException.budgetExceeded(msg);
        }

        checkSoftAlert(key, result.dailySpentMicroUsd(), dailyLimitMicro, model);
        return new BudgetReservation(dailyKey, monthlyKey, reserveMicro);
    }

    public HmsUsageLedger settleUsage(
            HmsVirtualKey key,
            BudgetReservation reservation,
            String provider,
            String model,
            String userId,
            int promptTokens,
            int completionTokens,
            long latencyMs,
            String status
    ) {
        ModelPricingCatalog.CostBreakdown cost = pricingCatalog.calculate(model, promptTokens, completionTokens);
        long actualMicro = ModelPricingCatalog.toMicroUsd(cost.costUsd());
        long deltaMicro = actualMicro - reservation.reservedMicroUsd();
        counterStore.settle(
                reservation.dailyKey(), reservation.monthlyKey(),
                deltaMicro, DAILY_TTL_SECONDS, MONTHLY_TTL_SECONDS
        );

        HmsUsageLedger entry = new HmsUsageLedger();
        entry.setRequestId("req_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20));
        entry.setTenantId(key.getTenantId());
        entry.setDeptId(key.getDeptId());
        entry.setProfileId(key.getProfileId());
        entry.setVirtualKeyId(key.getId());
        entry.setUserId(userId);
        entry.setProvider(provider);
        entry.setModel(model);
        entry.setPromptTokens(promptTokens);
        entry.setCompletionTokens(completionTokens);
        entry.setTotalTokens(promptTokens + completionTokens);
        entry.setCostUsd(cost.costUsd());
        entry.setCostCny(cost.costCny());
        entry.setStatus(status);
        entry.setLatencyMs(latencyMs);
        entry.setCreatedAt(LocalDateTime.now());
        if (usageLedgerMapper != null) {
            usageLedgerMapper.insert(entry);
        }
        if (auditService != null) {
            auditService.record(new AuditEventRecord(
                    key.getTenantId(), key.getDeptId(), userId, key.getProfileId(),
                    "LLM_PROXY_CALL", model, promptTokens, completionTokens, promptTokens + completionTokens,
                    cost.costUsd(), cost.costCny(), "ALLOW", null, 200, latencyMs,
                    "模型代理转发 " + provider + "/" + model + " (" + (promptTokens + completionTokens) + " tokens, $" + cost.costUsd() + ")",
                    null
            ));
        }
        return entry;
    }

    public void releaseReservationOnFailure(BudgetReservation reservation) {
        if (reservation == null) {
            return;
        }
        counterStore.settle(
                reservation.dailyKey(), reservation.monthlyKey(),
                -reservation.reservedMicroUsd(), DAILY_TTL_SECONDS, MONTHLY_TTL_SECONDS
        );
    }

    public List<DepartmentBudgetView> listBudgets(UserContext caller) {
        LambdaQueryWrapper<HmsVirtualKey> wrapper = new LambdaQueryWrapper<HmsVirtualKey>()
                .eq(HmsVirtualKey::getTenantId, caller.tenantId());
        if (!caller.isOrgAdmin()) {
            wrapper.eq(HmsVirtualKey::getDeptId, caller.deptId());
        }
        wrapper.orderByAsc(HmsVirtualKey::getId);
        return virtualKeyMapper.selectList(wrapper).stream()
                .map(this::toBudgetView)
                .toList();
    }

    public DepartmentBudgetView updateBudget(UserContext caller, Long keyId, UpdateBudgetCommand cmd) {
        authContextService.assertRole(caller, Role.ORG_ADMIN);
        HmsVirtualKey key = virtualKeyMapper.selectById(keyId);
        if (key == null) {
            throw ApiException.notFound("预算配置不存在: " + keyId);
        }
        authContextService.assertTenantAccess(caller, key.getTenantId());
        if (cmd.dailyBudgetUsd() != null) {
            if (cmd.dailyBudgetUsd().compareTo(BigDecimal.ZERO) < 0) {
                throw ApiException.badRequest("INVALID_BUDGET", "日预算不能为负数");
            }
            key.setDailyBudgetUsd(cmd.dailyBudgetUsd().setScale(6, RoundingMode.HALF_UP));
            key.setDailyBudgetCny(pricingCatalog.toCny(cmd.dailyBudgetUsd()));
        }
        if (cmd.monthlyBudgetUsd() != null) {
            if (cmd.monthlyBudgetUsd().compareTo(BigDecimal.ZERO) < 0) {
                throw ApiException.badRequest("INVALID_BUDGET", "月预算不能为负数");
            }
            key.setMonthlyBudgetUsd(cmd.monthlyBudgetUsd().setScale(6, RoundingMode.HALF_UP));
            key.setMonthlyBudgetCny(pricingCatalog.toCny(cmd.monthlyBudgetUsd()));
        }
        if (cmd.softAlertRatio() != null) {
            key.setSoftAlertRatio(cmd.softAlertRatio().setScale(4, RoundingMode.HALF_UP));
        }
        if (cmd.status() != null && !cmd.status().isBlank()) {
            key.setStatus(cmd.status().trim().toUpperCase());
        }
        key.setUpdatedAt(LocalDateTime.now());
        virtualKeyMapper.updateById(key);

        auditService.record(AuditEventRecord.simple(
                caller.tenantId(), key.getDeptId(), caller.userId(), key.getProfileId(),
                "BUDGET_POLICY_UPDATED", 200,
                "调整部门 " + key.getDeptId() + " 预算上限: 日=$" + key.getDailyBudgetUsd() + " / 月=$" + key.getMonthlyBudgetUsd()
        ));
        return toBudgetView(key);
    }

    public DepartmentBudgetView resetSpend(UserContext caller, Long keyId) {
        authContextService.assertRole(caller, Role.ORG_ADMIN);
        HmsVirtualKey key = virtualKeyMapper.selectById(keyId);
        if (key == null) {
            throw ApiException.notFound("预算配置不存在: " + keyId);
        }
        authContextService.assertTenantAccess(caller, key.getTenantId());
        counterStore.reset(dailyKey(key.getTenantId(), key.getDeptId()), monthlyKey(key.getTenantId(), key.getDeptId()));
        auditService.record(AuditEventRecord.simple(
                caller.tenantId(), key.getDeptId(), caller.userId(), key.getProfileId(),
                "BUDGET_COUNTER_RESET", 200,
                "重置部门 " + key.getDeptId() + " 实时预算计数器"
        ));
        return toBudgetView(key);
    }

    public List<HmsUsageLedger> listLedger(UserContext caller, String deptId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        LambdaQueryWrapper<HmsUsageLedger> wrapper = new LambdaQueryWrapper<HmsUsageLedger>()
                .eq(HmsUsageLedger::getTenantId, caller.tenantId());
        if (caller.isOrgAdmin()) {
            if (deptId != null && !deptId.isBlank()) {
                wrapper.eq(HmsUsageLedger::getDeptId, deptId.trim());
            }
        } else {
            wrapper.eq(HmsUsageLedger::getDeptId, caller.deptId());
        }
        wrapper.orderByDesc(HmsUsageLedger::getId).last("LIMIT " + safeLimit);
        return usageLedgerMapper.selectList(wrapper);
    }

    private DepartmentBudgetView toBudgetView(HmsVirtualKey key) {
        BudgetCounterStore.SpendSnapshot spend = counterStore.currentSpend(
                dailyKey(key.getTenantId(), key.getDeptId()),
                monthlyKey(key.getTenantId(), key.getDeptId())
        );
        BigDecimal dailySpentUsd = ModelPricingCatalog.fromMicroUsd(spend.dailySpentMicroUsd());
        BigDecimal monthlySpentUsd = ModelPricingCatalog.fromMicroUsd(spend.monthlySpentMicroUsd());
        double dailyRatio = key.getDailyBudgetUsd().compareTo(BigDecimal.ZERO) > 0
                ? dailySpentUsd.divide(key.getDailyBudgetUsd(), 4, RoundingMode.HALF_UP).doubleValue()
                : 1.0;
        String breakerStatus = "OK";
        if (dailySpentUsd.compareTo(key.getDailyBudgetUsd()) >= 0
                || monthlySpentUsd.compareTo(key.getMonthlyBudgetUsd()) >= 0) {
            breakerStatus = "CIRCUIT_OPEN";
        } else if (dailyRatio >= key.getSoftAlertRatio().doubleValue()) {
            breakerStatus = "SOFT_ALERT";
        }
        return new DepartmentBudgetView(
                key.getId(),
                key.getTenantId(),
                key.getDeptId(),
                key.getProfileId(),
                key.getKeyName(),
                key.getKeyPrefix(),
                key.getDailyBudgetUsd(),
                key.getMonthlyBudgetUsd(),
                key.getDailyBudgetCny(),
                key.getMonthlyBudgetCny(),
                dailySpentUsd,
                pricingCatalog.toCny(dailySpentUsd),
                monthlySpentUsd,
                pricingCatalog.toCny(monthlySpentUsd),
                key.getSoftAlertRatio(),
                breakerStatus,
                key.getStatus()
        );
    }

    private void checkSoftAlert(HmsVirtualKey key, long dailySpentMicro, long dailyLimitMicro, String model) {
        if (dailyLimitMicro <= 0 || key.getSoftAlertRatio() == null || auditService == null) {
            return;
        }
        double ratio = (double) dailySpentMicro / (double) dailyLimitMicro;
        if (ratio >= key.getSoftAlertRatio().doubleValue()) {
            auditService.record(new AuditEventRecord(
                    key.getTenantId(), key.getDeptId(), null, key.getProfileId(),
                    "BUDGET_SOFT_ALERT", model, 0, 0, 0,
                    BigDecimal.ZERO, BigDecimal.ZERO, "ALLOW", null, 200, 0L,
                    String.format("部门 %s 日预算消耗已达 %.1f%%", key.getDeptId(), ratio * 100.0),
                    null
            ));
        }
    }

    String dailyKey(String tenantId, String deptId) {
        String day = LocalDate.now(clock.withZone(ZoneOffset.UTC)).format(DAY_FMT);
        return "hms:budget:d:" + tenantId + ":" + deptId + ":" + day;
    }

    String monthlyKey(String tenantId, String deptId) {
        String month = YearMonth.now(clock.withZone(ZoneOffset.UTC)).format(MONTH_FMT);
        return "hms:budget:m:" + tenantId + ":" + deptId + ":" + month;
    }

    public record BudgetReservation(String dailyKey, String monthlyKey, long reservedMicroUsd) {
    }

    public record UpdateBudgetCommand(
            BigDecimal dailyBudgetUsd,
            BigDecimal monthlyBudgetUsd,
            BigDecimal softAlertRatio,
            String status
    ) {
    }

    public record DepartmentBudgetView(
            Long id,
            String tenantId,
            String deptId,
            Long profileId,
            String keyName,
            String keyPrefix,
            BigDecimal dailyBudgetUsd,
            BigDecimal monthlyBudgetUsd,
            BigDecimal dailyBudgetCny,
            BigDecimal monthlyBudgetCny,
            BigDecimal dailySpentUsd,
            BigDecimal dailySpentCny,
            BigDecimal monthlySpentUsd,
            BigDecimal monthlySpentCny,
            BigDecimal softAlertRatio,
            String breakerStatus,
            String status
    ) {
    }
}
