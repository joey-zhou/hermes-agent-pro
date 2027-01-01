package io.github.joeyzhou.hermes.memory;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.github.joeyzhou.hermes.audit.AuditEventRecord;
import io.github.joeyzhou.hermes.audit.AuditService;
import io.github.joeyzhou.hermes.auth.AuthContextService;
import io.github.joeyzhou.hermes.auth.Role;
import io.github.joeyzhou.hermes.auth.UserContext;
import io.github.joeyzhou.hermes.common.ApiException;
import io.github.joeyzhou.hermes.memory.entity.HmsMemoryRoutingPolicy;
import io.github.joeyzhou.hermes.memory.mapper.HmsMemoryRoutingPolicyMapper;
import io.github.joeyzhou.hermes.runtime.entity.HmsTenantProfile;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * 多 Provider 记忆路由策略引擎：打破上游单 Memory Provider 限制，按租户 / 部门 / 数据敏感等级路由并 Fail-Closed 拦截越权跨区读取。
 */
@Service
public class MemoryRoutingService {

    private static final Pattern SAFE_CODE = Pattern.compile("^[a-z0-9][a-z0-9_-]{1,62}$");
    private static final Pattern SAFE_NAMESPACE = Pattern.compile("^[a-z0-9][a-z0-9_.:/-]{1,126}$");

    private final HmsMemoryRoutingPolicyMapper policyMapper;
    private final AuthContextService authContextService;
    private final AuditService auditService;

    public MemoryRoutingService(
            HmsMemoryRoutingPolicyMapper policyMapper,
            AuthContextService authContextService,
            AuditService auditService
    ) {
        this.policyMapper = policyMapper;
        this.authContextService = authContextService;
        this.auditService = auditService;
    }

    public List<HmsMemoryRoutingPolicy> listPolicies(UserContext caller) {
        LambdaQueryWrapper<HmsMemoryRoutingPolicy> wrapper = new LambdaQueryWrapper<HmsMemoryRoutingPolicy>()
                .eq(HmsMemoryRoutingPolicy::getTenantId, caller.tenantId());
        if (!caller.isOrgAdmin()) {
            wrapper.and(w -> w.eq(HmsMemoryRoutingPolicy::getDeptId, caller.deptId())
                    .or()
                    .eq(HmsMemoryRoutingPolicy::getDeptId, "*"));
        }
        wrapper.orderByAsc(HmsMemoryRoutingPolicy::getPriority)
                .orderByAsc(HmsMemoryRoutingPolicy::getId);
        return policyMapper.selectList(wrapper);
    }

    public HmsMemoryRoutingPolicy createPolicy(UserContext caller, CreatePolicyCommand cmd) {
        authContextService.assertRole(caller, Role.ORG_ADMIN);
        String policyCode = normalizeIdentifier("policyCode", cmd.policyCode());
        String deptId = normalizeDeptId(cmd.deptId());
        SensitivityLevel level = SensitivityLevel.parse(cmd.sensitivityLevel());
        MemoryProviderType provider = MemoryProviderType.parse(cmd.providerType());
        String namespace = normalizeNamespace(cmd.namespace());
        String endpointUrl = normalizeEndpoint(cmd.endpointUrl());

        HmsMemoryRoutingPolicy duplicate = policyMapper.selectOne(new LambdaQueryWrapper<HmsMemoryRoutingPolicy>()
                .eq(HmsMemoryRoutingPolicy::getTenantId, caller.tenantId())
                .eq(HmsMemoryRoutingPolicy::getPolicyCode, policyCode));
        if (duplicate != null) {
            throw ApiException.badRequest("MEMORY_POLICY_EXISTS", "记忆路由策略编码已存在: " + policyCode);
        }

        HmsMemoryRoutingPolicy policy = new HmsMemoryRoutingPolicy();
        policy.setPolicyCode(policyCode);
        policy.setTenantId(caller.tenantId());
        policy.setDeptId(deptId);
        policy.setSensitivityLevel(level.name());
        policy.setProviderType(provider.name());
        policy.setEndpointUrl(endpointUrl);
        policy.setNamespace(namespace);
        policy.setAllowCrossZoneRead(Boolean.TRUE.equals(cmd.allowCrossZoneRead()));
        policy.setPriority(cmd.priority() != null ? cmd.priority() : 100);
        policy.setEnabled(cmd.enabled() == null || cmd.enabled());
        policy.setDescription(trimMax(cmd.description(), 255));
        policy.setCreatedBy(caller.userId());
        policy.setCreatedAt(LocalDateTime.now());
        policy.setUpdatedAt(LocalDateTime.now());
        policyMapper.insert(policy);

        recordAudit(new AuditEventRecord(
                caller.tenantId(), deptId, caller.userId(), null,
                "MEMORY_POLICY_CREATED", null, 0, 0, 0,
                BigDecimal.ZERO, BigDecimal.ZERO, "ALLOW", null, 200, 0L,
                "创建记忆路由策略 " + policyCode + " -> " + provider.name() + ":" + namespace,
                null
        ));
        return policy;
    }

    public HmsMemoryRoutingPolicy updatePolicy(UserContext caller, Long id, UpdatePolicyCommand cmd) {
        authContextService.assertRole(caller, Role.ORG_ADMIN);
        HmsMemoryRoutingPolicy policy = policyMapper.selectById(id);
        if (policy == null) {
            throw ApiException.notFound("记忆路由策略不存在: " + id);
        }
        authContextService.assertTenantAccess(caller, policy.getTenantId());

        if (cmd.providerType() != null && !cmd.providerType().isBlank()) {
            policy.setProviderType(MemoryProviderType.parse(cmd.providerType()).name());
        }
        if (cmd.sensitivityLevel() != null && !cmd.sensitivityLevel().isBlank()) {
            policy.setSensitivityLevel(SensitivityLevel.parse(cmd.sensitivityLevel()).name());
        }
        if (cmd.endpointUrl() != null) {
            policy.setEndpointUrl(normalizeEndpoint(cmd.endpointUrl()));
        }
        if (cmd.namespace() != null && !cmd.namespace().isBlank()) {
            policy.setNamespace(normalizeNamespace(cmd.namespace()));
        }
        if (cmd.allowCrossZoneRead() != null) {
            policy.setAllowCrossZoneRead(cmd.allowCrossZoneRead());
        }
        if (cmd.priority() != null) {
            policy.setPriority(cmd.priority());
        }
        if (cmd.enabled() != null) {
            policy.setEnabled(cmd.enabled());
        }
        if (cmd.description() != null) {
            policy.setDescription(trimMax(cmd.description(), 255));
        }
        policy.setUpdatedAt(LocalDateTime.now());
        policyMapper.updateById(policy);

        recordAudit(new AuditEventRecord(
                caller.tenantId(), policy.getDeptId(), caller.userId(), null,
                "MEMORY_POLICY_UPDATED", null, 0, 0, 0,
                BigDecimal.ZERO, BigDecimal.ZERO, "ALLOW", null, 200, 0L,
                "更新记忆路由策略 " + policy.getPolicyCode() + " (enabled=" + policy.getEnabled()
                        + ", crossZone=" + policy.getAllowCrossZoneRead() + ")",
                null
        ));
        return policy;
    }

    public void deletePolicy(UserContext caller, Long id) {
        authContextService.assertRole(caller, Role.ORG_ADMIN);
        HmsMemoryRoutingPolicy policy = policyMapper.selectById(id);
        if (policy == null) {
            throw ApiException.notFound("记忆路由策略不存在: " + id);
        }
        authContextService.assertTenantAccess(caller, policy.getTenantId());
        policyMapper.deleteById(id);

        recordAudit(new AuditEventRecord(
                caller.tenantId(), policy.getDeptId(), caller.userId(), null,
                "MEMORY_POLICY_DELETED", null, 0, 0, 0,
                BigDecimal.ZERO, BigDecimal.ZERO, "ALLOW", null, 200, 0L,
                "删除记忆路由策略 " + policy.getPolicyCode(),
                null
        ));
    }

    /**
     * 按租户 / 部门 / 数据敏感等级匹配最优启用策略；无满足等级策略或跨区未双向授权时 Fail-Closed 拒绝。
     */
    public MemoryRouteDecision resolveRoute(
            String tenantId,
            String deptId,
            Long profileId,
            String userId,
            String requestedSensitivity,
            String requestedZone
    ) {
        SensitivityLevel effectiveLevel = SensitivityLevel.parse(requestedSensitivity);
        List<HmsMemoryRoutingPolicy> tenantPolicies = policyMapper.selectList(
                new LambdaQueryWrapper<HmsMemoryRoutingPolicy>()
                        .eq(HmsMemoryRoutingPolicy::getTenantId, tenantId)
                        .eq(HmsMemoryRoutingPolicy::getEnabled, true)
        );

        HmsMemoryRoutingPolicy matched = tenantPolicies.stream()
                .filter(p -> Boolean.TRUE.equals(p.getEnabled()))
                .filter(p -> deptId.equalsIgnoreCase(p.getDeptId()) || "*".equals(p.getDeptId()))
                .filter(p -> SensitivityLevel.parse(p.getSensitivityLevel()).rank() >= effectiveLevel.rank())
                .min(Comparator
                        .comparingInt((HmsMemoryRoutingPolicy p) -> deptId.equalsIgnoreCase(p.getDeptId()) ? 0 : 1)
                        .thenComparingInt(p -> {
                            int delta = SensitivityLevel.parse(p.getSensitivityLevel()).rank() - effectiveLevel.rank();
                            return delta;
                        })
                        .thenComparingInt(p -> p.getPriority() != null ? p.getPriority() : 100)
                        .thenComparingLong(p -> p.getId() != null ? p.getId() : Long.MAX_VALUE))
                .orElse(null);

        if (matched == null) {
            String reason = String.format(
                    "无匹配记忆路由策略（tenant=%s, dept=%s, sensitivity=%s），Fail-Closed 已拒绝访问",
                    tenantId, deptId, effectiveLevel.name());
            recordAudit(new AuditEventRecord(
                    tenantId, deptId, userId, profileId,
                    "MEMORY_ROUTE_DENIED", null, 0, 0, 0,
                    BigDecimal.ZERO, BigDecimal.ZERO, "BLOCK", null, 403, 0L,
                    reason, null
            ));
            throw ApiException.forbidden(reason);
        }

        boolean crossZoneApproved = false;
        String normalizedZone = requestedZone == null ? "" : requestedZone.trim().toLowerCase(Locale.ROOT);
        if (!normalizedZone.isEmpty() && !isOwnZone(normalizedZone, deptId, matched)) {
            // 跨区读取须同时满足：发起方策略放行、目标区存在策略且放行、目标区敏感等级不高于本次请求等级。
            if (!Boolean.TRUE.equals(matched.getAllowCrossZoneRead())) {
                denyCrossZone(tenantId, deptId, profileId, userId, normalizedZone,
                        "策略 " + matched.getPolicyCode() + " 禁止跨区读取记忆区: " + normalizedZone);
            }
            List<HmsMemoryRoutingPolicy> targetMatches = tenantPolicies.stream()
                    .filter(p -> Boolean.TRUE.equals(p.getEnabled()))
                    .filter(p -> matchesZoneToken(p, normalizedZone))
                    .toList();
            if (targetMatches.isEmpty()) {
                denyCrossZone(tenantId, deptId, profileId, userId, normalizedZone,
                        "目标记忆区未登记或未启用，Fail-Closed 拒绝跨区读取: " + normalizedZone);
            }
            for (HmsMemoryRoutingPolicy target : targetMatches) {
                if (!Boolean.TRUE.equals(target.getAllowCrossZoneRead())) {
                    denyCrossZone(tenantId, deptId, profileId, userId, normalizedZone,
                            "目标记忆区策略 " + target.getPolicyCode() + " 禁止外部跨区读取");
                }
                SensitivityLevel targetLevel = SensitivityLevel.parse(target.getSensitivityLevel());
                if (targetLevel.rank() > effectiveLevel.rank()) {
                    denyCrossZone(tenantId, deptId, profileId, userId, normalizedZone,
                            "禁止低敏感上下文（" + effectiveLevel + "）读取高敏感记忆区（" + targetLevel + "）");
                }
            }
            crossZoneApproved = true;
            recordAudit(new AuditEventRecord(
                    tenantId, deptId, userId, profileId,
                    "MEMORY_CROSS_ZONE_ALLOWED", null, 0, 0, 0,
                    BigDecimal.ZERO, BigDecimal.ZERO, "ALLOW", null, 200, 0L,
                    "已授权跨区记忆读取: " + deptId + " -> " + normalizedZone + " (" + matched.getPolicyCode() + ")",
                    null
            ));
        }

        return new MemoryRouteDecision(
                matched.getId(),
                matched.getPolicyCode(),
                matched.getTenantId(),
                deptId,
                effectiveLevel.name(),
                matched.getProviderType(),
                matched.getEndpointUrl() == null ? "" : matched.getEndpointUrl(),
                matched.getNamespace(),
                Boolean.TRUE.equals(matched.getAllowCrossZoneRead()),
                crossZoneApproved
        );
    }

    public MemoryRouteDecision resolveForProfile(
            HmsTenantProfile profile,
            String userId,
            String requestedSensitivity,
            String requestedZone
    ) {
        String effectiveSensitivity = (requestedSensitivity != null && !requestedSensitivity.isBlank())
                ? requestedSensitivity
                : profile.getSensitivityLevel();
        return resolveRoute(
                profile.getTenantId(), profile.getDeptId(), profile.getId(),
                userId, effectiveSensitivity, requestedZone
        );
    }

    private void denyCrossZone(
            String tenantId,
            String deptId,
            Long profileId,
            String userId,
            String targetZone,
            String reason
    ) {
        recordAudit(new AuditEventRecord(
                tenantId, deptId, userId, profileId,
                "MEMORY_CROSS_ZONE_DENIED", null, 0, 0, 0,
                BigDecimal.ZERO, BigDecimal.ZERO, "BLOCK", null, 403, 0L,
                reason, "{\"targetZone\":\"" + targetZone.replace("\"", "") + "\"}"
        ));
        throw ApiException.forbidden(reason);
    }

    private static boolean isOwnZone(String normalizedZone, String deptId, HmsMemoryRoutingPolicy matched) {
        return normalizedZone.equals(deptId.toLowerCase(Locale.ROOT))
                || normalizedZone.equals(matched.getNamespace().toLowerCase(Locale.ROOT))
                || normalizedZone.equals(matched.getPolicyCode().toLowerCase(Locale.ROOT));
    }

    private static boolean matchesZoneToken(HmsMemoryRoutingPolicy p, String normalizedZone) {
        if ("*".equals(normalizedZone)) {
            return false;
        }
        return normalizedZone.equals(p.getDeptId().toLowerCase(Locale.ROOT))
                || normalizedZone.equals(p.getNamespace().toLowerCase(Locale.ROOT))
                || normalizedZone.equals(p.getPolicyCode().toLowerCase(Locale.ROOT));
    }

    private void recordAudit(AuditEventRecord event) {
        if (auditService != null) {
            auditService.record(event);
        }
    }

    private static String normalizeIdentifier(String field, String raw) {
        String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (!SAFE_CODE.matcher(value).matches()) {
            throw ApiException.badRequest("INVALID_IDENTIFIER", field + " 仅允许小写字母、数字、中划线和下划线");
        }
        return value;
    }

    private static String normalizeDeptId(String raw) {
        String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if ("*".equals(value)) {
            return "*";
        }
        if (!SAFE_CODE.matcher(value).matches()) {
            throw ApiException.badRequest("INVALID_DEPT_ID", "部门 ID 仅允许小写字母、数字、中划线、下划线或 *");
        }
        return value;
    }

    private static String normalizeNamespace(String raw) {
        String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (!SAFE_NAMESPACE.matcher(value).matches() || value.contains("..")) {
            throw ApiException.badRequest("INVALID_NAMESPACE", "命名空间格式非法，禁止包含路径穿越");
        }
        return value;
    }

    private static String normalizeEndpoint(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        String lower = value.toLowerCase(Locale.ROOT);
        boolean validScheme = lower.startsWith("http://") || lower.startsWith("https://")
                || lower.startsWith("redis://") || lower.startsWith("rediss://")
                || lower.startsWith("postgres://") || lower.startsWith("postgresql://");
        if (!validScheme) {
            throw ApiException.badRequest("INVALID_ENDPOINT", "记忆后端地址须使用 http(s)/redis(s)/postgres(ql) 协议");
        }
        return value;
    }

    private static String trimMax(String value, int maxLen) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= maxLen ? trimmed : trimmed.substring(0, maxLen);
    }

    public record CreatePolicyCommand(
            String policyCode,
            String deptId,
            String sensitivityLevel,
            String providerType,
            String endpointUrl,
            String namespace,
            Boolean allowCrossZoneRead,
            Integer priority,
            Boolean enabled,
            String description
    ) {
    }

    public record UpdatePolicyCommand(
            String sensitivityLevel,
            String providerType,
            String endpointUrl,
            String namespace,
            Boolean allowCrossZoneRead,
            Integer priority,
            Boolean enabled,
            String description
    ) {
    }

    public record MemoryRouteDecision(
            Long policyId,
            String policyCode,
            String tenantId,
            String deptId,
            String sensitivityLevel,
            String providerType,
            String endpointUrl,
            String namespace,
            boolean allowCrossZoneRead,
            boolean crossZoneApproved
    ) {
        public Map<String, String> toHeaders() {
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("X-Hermes-Memory-Provider", providerType);
            headers.put("X-Hermes-Memory-Namespace", namespace);
            headers.put("X-Hermes-Memory-Policy", policyCode);
            headers.put("X-Hermes-Data-Sensitivity", sensitivityLevel);
            if (endpointUrl != null && !endpointUrl.isBlank()) {
                headers.put("X-Hermes-Memory-Endpoint", endpointUrl);
            }
            return Map.copyOf(headers);
        }
    }
}
