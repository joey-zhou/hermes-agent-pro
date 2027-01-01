package io.github.joeyzhou.hermes.catalog;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.github.joeyzhou.hermes.audit.AuditEventRecord;
import io.github.joeyzhou.hermes.audit.AuditService;
import io.github.joeyzhou.hermes.auth.AuthContextService;
import io.github.joeyzhou.hermes.auth.Role;
import io.github.joeyzhou.hermes.auth.UserContext;
import io.github.joeyzhou.hermes.catalog.entity.HmsProfileCatalogItem;
import io.github.joeyzhou.hermes.catalog.mapper.HmsProfileCatalogItemMapper;
import io.github.joeyzhou.hermes.common.ApiException;
import io.github.joeyzhou.hermes.guard.GuardMode;
import io.github.joeyzhou.hermes.memory.SensitivityLevel;
import io.github.joeyzhou.hermes.runtime.ProfilePoolManager;
import io.github.joeyzhou.hermes.runtime.RuntimeMode;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 企业内部受控 Profile 模板目录：管理草稿 -> 待审批 -> 已发布 -> 已下架状态机，并阻止克隆时私自提权。
 */
@Service
public class ProfileCatalogService {

    private static final Pattern SAFE_CODE = Pattern.compile("^[a-z0-9][a-z0-9_-]{1,62}$");

    private final HmsProfileCatalogItemMapper catalogMapper;
    private final ProfilePoolManager profilePoolManager;
    private final AuthContextService authContextService;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    public ProfileCatalogService(
            HmsProfileCatalogItemMapper catalogMapper,
            ProfilePoolManager profilePoolManager,
            AuthContextService authContextService,
            AuditService auditService,
            ObjectMapper objectMapper
    ) {
        this.catalogMapper = catalogMapper;
        this.profilePoolManager = profilePoolManager;
        this.authContextService = authContextService;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    public List<HmsProfileCatalogItem> listTemplates(UserContext caller, String statusFilter) {
        CatalogStatus requested = CatalogStatus.parse(statusFilter);
        LambdaQueryWrapper<HmsProfileCatalogItem> wrapper = new LambdaQueryWrapper<HmsProfileCatalogItem>()
                .eq(HmsProfileCatalogItem::getTenantId, caller.tenantId());
        if (caller.role() == Role.MEMBER) {
            if (requested != null && requested != CatalogStatus.PUBLISHED) {
                throw ApiException.forbidden("普通成员仅可浏览已发布的标准 Profile 模板");
            }
            wrapper.eq(HmsProfileCatalogItem::getStatus, CatalogStatus.PUBLISHED.name());
        } else if (requested != null) {
            wrapper.eq(HmsProfileCatalogItem::getStatus, requested.name());
        }
        wrapper.orderByDesc(HmsProfileCatalogItem::getId);
        return catalogMapper.selectList(wrapper);
    }

    public HmsProfileCatalogItem createDraft(UserContext caller, CreateTemplateCommand cmd) {
        authContextService.assertRole(caller, Role.ORG_ADMIN, Role.BUILDER);
        String templateCode = normalizeCode("templateCode", cmd.templateCode());
        ToolTier toolTier = ToolTier.parse(cmd.toolTier());
        GuardMode guardMode = parseGuardMode(cmd.guardMode());
        SensitivityLevel sensitivity = SensitivityLevel.parse(cmd.sensitivityLevel());
        RuntimeMode runtimeMode = parseRuntimeMode(cmd.runtimeMode());
        BigDecimal daily = cmd.dailyBudgetUsd() != null ? cmd.dailyBudgetUsd() : new BigDecimal("5.000000");
        BigDecimal monthly = cmd.monthlyBudgetUsd() != null ? cmd.monthlyBudgetUsd() : new BigDecimal("100.000000");
        validateBudgetPair(daily, monthly);
        String skillsJson = normalizeStringArrayJson(cmd.allowedSkillsJson());
        String mcpsJson = normalizeStringArrayJson(cmd.allowedMcpsJson());

        HmsProfileCatalogItem duplicate = catalogMapper.selectOne(new LambdaQueryWrapper<HmsProfileCatalogItem>()
                .eq(HmsProfileCatalogItem::getTenantId, caller.tenantId())
                .eq(HmsProfileCatalogItem::getTemplateCode, templateCode));
        if (duplicate != null) {
            throw ApiException.badRequest("CATALOG_TEMPLATE_EXISTS", "模板编码已存在: " + templateCode);
        }

        HmsProfileCatalogItem item = new HmsProfileCatalogItem();
        item.setTemplateCode(templateCode);
        item.setTenantId(caller.tenantId());
        item.setDisplayName(cmd.displayName().trim());
        item.setCategory(cmd.category() != null && !cmd.category().isBlank()
                ? cmd.category().trim().toLowerCase(Locale.ROOT) : "general");
        item.setDescription(trimMax(cmd.description(), 512));
        item.setVersion(cmd.version() != null && !cmd.version().isBlank() ? cmd.version().trim() : "1.0.0");
        item.setStatus(CatalogStatus.DRAFT.name());
        item.setRuntimeMode(runtimeMode.name());
        item.setDefaultModel(cmd.defaultModel() != null && !cmd.defaultModel().isBlank()
                ? cmd.defaultModel().trim() : "gpt-4o-mini");
        item.setToolTier(toolTier.name());
        item.setAllowedSkillsJson(skillsJson);
        item.setAllowedMcpsJson(mcpsJson);
        item.setGuardMode(guardMode.name());
        item.setSensitivityLevel(sensitivity.name());
        item.setDailyBudgetUsd(daily);
        item.setMonthlyBudgetUsd(monthly);
        item.setMemoryPolicyCode(trimMax(cmd.memoryPolicyCode(), 64));
        item.setSubmittedBy(caller.userId());
        item.setCreatedAt(LocalDateTime.now());
        item.setUpdatedAt(LocalDateTime.now());
        catalogMapper.insert(item);

        recordAudit(new AuditEventRecord(
                caller.tenantId(), caller.deptId(), caller.userId(), null,
                "CATALOG_DRAFT_CREATED", null, 0, 0, 0,
                BigDecimal.ZERO, BigDecimal.ZERO, "ALLOW", null, 200, 0L,
                "创建 Profile 模板草稿 " + templateCode + " (" + toolTier + ")", null
        ));
        return item;
    }

    public HmsProfileCatalogItem submitForReview(UserContext caller, Long id) {
        authContextService.assertRole(caller, Role.ORG_ADMIN, Role.BUILDER);
        HmsProfileCatalogItem item = requireInTenant(caller, id);
        if (!CatalogStatus.DRAFT.name().equals(item.getStatus())) {
            throw ApiException.badRequest("INVALID_CATALOG_TRANSITION",
                    "仅草稿状态可提交审批，当前状态: " + item.getStatus());
        }
        item.setStatus(CatalogStatus.PENDING_REVIEW.name());
        item.setSubmittedBy(caller.userId());
        item.setUpdatedAt(LocalDateTime.now());
        catalogMapper.updateById(item);

        recordAudit(new AuditEventRecord(
                caller.tenantId(), caller.deptId(), caller.userId(), null,
                "CATALOG_SUBMITTED", null, 0, 0, 0,
                BigDecimal.ZERO, BigDecimal.ZERO, "ALLOW", null, 200, 0L,
                "提交 Profile 模板审批: " + item.getTemplateCode(), null
        ));
        return item;
    }

    public HmsProfileCatalogItem review(UserContext caller, Long id, boolean approve, String comment) {
        authContextService.assertRole(caller, Role.ORG_ADMIN);
        HmsProfileCatalogItem item = requireInTenant(caller, id);
        if (!CatalogStatus.PENDING_REVIEW.name().equals(item.getStatus())) {
            throw ApiException.badRequest("INVALID_CATALOG_TRANSITION",
                    "仅待审批状态可执行审核，当前状态: " + item.getStatus());
        }
        CatalogStatus next = approve ? CatalogStatus.PUBLISHED : CatalogStatus.DRAFT;
        item.setStatus(next.name());
        item.setReviewedBy(caller.userId());
        item.setReviewComment(trimMax(comment, 512));
        item.setReviewedAt(LocalDateTime.now());
        item.setUpdatedAt(LocalDateTime.now());
        catalogMapper.updateById(item);

        recordAudit(new AuditEventRecord(
                caller.tenantId(), caller.deptId(), caller.userId(), null,
                approve ? "CATALOG_APPROVED" : "CATALOG_REJECTED", null, 0, 0, 0,
                BigDecimal.ZERO, BigDecimal.ZERO, approve ? "ALLOW" : "BLOCK", null, 200, 0L,
                (approve ? "批准上架" : "驳回退回草稿") + " Profile 模板: " + item.getTemplateCode(), null
        ));
        return item;
    }

    public HmsProfileCatalogItem deprecate(UserContext caller, Long id, String reason) {
        authContextService.assertRole(caller, Role.ORG_ADMIN);
        HmsProfileCatalogItem item = requireInTenant(caller, id);
        if (!CatalogStatus.PUBLISHED.name().equals(item.getStatus())) {
            throw ApiException.badRequest("INVALID_CATALOG_TRANSITION",
                    "仅已发布模板可执行下架，当前状态: " + item.getStatus());
        }
        item.setStatus(CatalogStatus.DEPRECATED.name());
        item.setReviewedBy(caller.userId());
        item.setReviewComment(trimMax(reason, 512));
        item.setReviewedAt(LocalDateTime.now());
        item.setUpdatedAt(LocalDateTime.now());
        catalogMapper.updateById(item);

        recordAudit(new AuditEventRecord(
                caller.tenantId(), caller.deptId(), caller.userId(), null,
                "CATALOG_DEPRECATED", null, 0, 0, 0,
                BigDecimal.ZERO, BigDecimal.ZERO, "ALLOW", null, 200, 0L,
                "下架 Profile 模板: " + item.getTemplateCode(), null
        ));
        return item;
    }

    /**
     * 从已发布模板克隆隔离实例；成员可自助选用，但任何超权限/超预算/放宽护栏的参数请求均会被拒绝。
     */
    public ProfilePoolManager.ProfileView cloneToProfile(
            UserContext caller,
            Long templateId,
            CloneTemplateCommand cmd
    ) {
        HmsProfileCatalogItem template = requireInTenant(caller, templateId);
        if (!CatalogStatus.PUBLISHED.name().equals(template.getStatus())) {
            throw ApiException.forbidden("仅允许从已发布的标准目录模板克隆实例，当前状态: " + template.getStatus());
        }

        String targetDeptId = resolveTargetDept(caller, cmd.deptId());
        String profileCode = normalizeCode("profileCode", cmd.profileCode());
        String deptName = (cmd.deptName() != null && !cmd.deptName().isBlank())
                ? cmd.deptName().trim() : template.getDisplayName() + " (" + targetDeptId + ")";

        // 严禁克隆时私自提权：校验工具档位、预算上限、护栏严格度、数据敏感等级及 Skills/MCP 子集边界。
        ToolTier templateTier = ToolTier.parse(template.getToolTier());
        if (cmd.requestedToolTier() != null && !cmd.requestedToolTier().isBlank()) {
            ToolTier requestedTier = ToolTier.parse(cmd.requestedToolTier());
            if (requestedTier.rank() > templateTier.rank()) {
                throw ApiException.forbidden("禁止超出模板授权的工具档位: " + requestedTier + " > " + templateTier);
            }
        }

        BigDecimal effectiveDaily = template.getDailyBudgetUsd();
        BigDecimal effectiveMonthly = template.getMonthlyBudgetUsd();
        if (cmd.requestedDailyBudgetUsd() != null) {
            if (cmd.requestedDailyBudgetUsd().compareTo(BigDecimal.ZERO) <= 0) {
                throw ApiException.badRequest("INVALID_BUDGET", "日预算上限必须大于 0");
            }
            if (cmd.requestedDailyBudgetUsd().compareTo(template.getDailyBudgetUsd()) > 0) {
                throw ApiException.forbidden("禁止超出模板日预算上限: " + template.getDailyBudgetUsd());
            }
            effectiveDaily = cmd.requestedDailyBudgetUsd();
        }
        if (cmd.requestedMonthlyBudgetUsd() != null) {
            if (cmd.requestedMonthlyBudgetUsd().compareTo(BigDecimal.ZERO) <= 0) {
                throw ApiException.badRequest("INVALID_BUDGET", "月预算上限必须大于 0");
            }
            if (cmd.requestedMonthlyBudgetUsd().compareTo(template.getMonthlyBudgetUsd()) > 0) {
                throw ApiException.forbidden("禁止超出模板月预算上限: " + template.getMonthlyBudgetUsd());
            }
            effectiveMonthly = cmd.requestedMonthlyBudgetUsd();
        }
        validateBudgetPair(effectiveDaily, effectiveMonthly);

        GuardMode templateGuard = parseGuardMode(template.getGuardMode());
        if (cmd.requestedGuardMode() != null && !cmd.requestedGuardMode().isBlank()) {
            GuardMode requestedGuard = parseGuardMode(cmd.requestedGuardMode());
            if (guardStrictness(requestedGuard) < guardStrictness(templateGuard)) {
                throw ApiException.forbidden("禁止放宽模板预置的安全护栏模式: " + requestedGuard + " < " + templateGuard);
            }
        }

        SensitivityLevel templateSensitivity = SensitivityLevel.parse(template.getSensitivityLevel());
        SensitivityLevel effectiveSensitivity = templateSensitivity;
        if (cmd.requestedSensitivityLevel() != null && !cmd.requestedSensitivityLevel().isBlank()) {
            SensitivityLevel requestedSensitivity = SensitivityLevel.parse(cmd.requestedSensitivityLevel());
            if (requestedSensitivity.rank() < templateSensitivity.rank()) {
                throw ApiException.forbidden("禁止降低模板数据敏感等级: " + requestedSensitivity + " < " + templateSensitivity);
            }
            effectiveSensitivity = requestedSensitivity;
        }

        String effectiveSkills = assertSubsetAllowlist(
                "Skills", template.getAllowedSkillsJson(), cmd.requestedAllowedSkillsJson());
        String effectiveMcps = assertSubsetAllowlist(
                "MCP", template.getAllowedMcpsJson(), cmd.requestedAllowedMcpsJson());

        ProfilePoolManager.CreateProfileCommand createCmd = new ProfilePoolManager.CreateProfileCommand(
                targetDeptId,
                deptName,
                profileCode,
                parseRuntimeMode(template.getRuntimeMode()),
                null,
                null,
                effectiveSkills,
                effectiveMcps,
                template.getDefaultModel(),
                effectiveDaily,
                effectiveMonthly
        );
        ProfilePoolManager.ProfileView created = profilePoolManager.provisionFromCatalog(
                caller, targetDeptId, createCmd, effectiveSensitivity.name(), template.getTemplateCode());

        recordAudit(new AuditEventRecord(
                caller.tenantId(), targetDeptId, caller.userId(), created.id(),
                "CATALOG_TEMPLATE_CLONED", template.getDefaultModel(), 0, 0, 0,
                BigDecimal.ZERO, BigDecimal.ZERO, "ALLOW", null, 200, 0L,
                "从模板 " + template.getTemplateCode() + " 克隆实例 " + profileCode + " (tier=" + templateTier + ")",
                null
        ));
        return created;
    }

    private HmsProfileCatalogItem requireInTenant(UserContext caller, Long id) {
        HmsProfileCatalogItem item = catalogMapper.selectById(id);
        if (item == null) {
            throw ApiException.notFound("Profile 模板不存在: " + id);
        }
        authContextService.assertTenantAccess(caller, item.getTenantId());
        return item;
    }

    private String resolveTargetDept(UserContext caller, String requestedDeptId) {
        if (caller.isOrgAdmin() && requestedDeptId != null && !requestedDeptId.isBlank()) {
            return normalizeCode("deptId", requestedDeptId);
        }
        if (requestedDeptId != null && !requestedDeptId.isBlank()
                && !caller.deptId().equalsIgnoreCase(requestedDeptId.trim())) {
            throw ApiException.forbidden("非管理员禁止跨部门克隆实例");
        }
        return caller.deptId();
    }

    private String assertSubsetAllowlist(String label, String templateJson, String requestedJson) {
        Set<String> allowed = parseStringArray(templateJson);
        if (requestedJson == null || requestedJson.isBlank()) {
            return serializeStringArray(allowed);
        }
        Set<String> requested = parseStringArray(requestedJson);
        for (String entry : requested) {
            if (!allowed.contains(entry)) {
                throw ApiException.forbidden("禁止私自扩展模板 " + label + " 授权: " + entry);
            }
        }
        return serializeStringArray(requested);
    }

    private Set<String> parseStringArray(String rawJson) {
        Set<String> result = new LinkedHashSet<>();
        if (rawJson == null || rawJson.isBlank()) {
            return result;
        }
        try {
            JsonNode node = objectMapper.readTree(rawJson);
            if (!node.isArray()) {
                throw ApiException.badRequest("INVALID_JSON_ARRAY", "授权列表必须是 JSON 字符串数组");
            }
            for (JsonNode elem : node) {
                String value = elem.asString("").trim();
                if (!value.isEmpty()) {
                    result.add(value);
                }
            }
            return result;
        } catch (ApiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw ApiException.badRequest("INVALID_JSON_ARRAY", "授权列表 JSON 格式错误");
        }
    }

    private String normalizeStringArrayJson(String rawJson) {
        return serializeStringArray(parseStringArray(rawJson));
    }

    private String serializeStringArray(Set<String> values) {
        return objectMapper.writeValueAsString(values);
    }

    private static int guardStrictness(GuardMode mode) {
        return switch (mode) {
            case BLOCK -> 3;
            case REQUIRE_APPROVAL -> 2;
            case AUDIT_ONLY -> 1;
        };
    }

    private static GuardMode parseGuardMode(String raw) {
        if (raw == null || raw.isBlank()) {
            return GuardMode.REQUIRE_APPROVAL;
        }
        try {
            return GuardMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw ApiException.badRequest("INVALID_GUARD_MODE", "不支持的护栏模式: " + raw);
        }
    }

    private static RuntimeMode parseRuntimeMode(String raw) {
        if (raw == null || raw.isBlank()) {
            return RuntimeMode.PROCESS_PROFILE;
        }
        try {
            return RuntimeMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw ApiException.badRequest("INVALID_RUNTIME_MODE", "不支持的运行模式: " + raw);
        }
    }

    private static void validateBudgetPair(BigDecimal daily, BigDecimal monthly) {
        if (daily.compareTo(BigDecimal.ZERO) <= 0 || monthly.compareTo(BigDecimal.ZERO) <= 0) {
            throw ApiException.badRequest("INVALID_BUDGET", "模板预算上限必须大于 0");
        }
        if (daily.compareTo(monthly) > 0) {
            throw ApiException.badRequest("INVALID_BUDGET", "日预算上限不能高于月预算上限");
        }
    }

    private static String normalizeCode(String field, String raw) {
        String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (!SAFE_CODE.matcher(value).matches()) {
            throw ApiException.badRequest("INVALID_IDENTIFIER", field + " 仅允许小写字母、数字、中划线和下划线");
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

    private void recordAudit(AuditEventRecord event) {
        if (auditService != null) {
            auditService.record(event);
        }
    }

    public record CreateTemplateCommand(
            String templateCode,
            String displayName,
            String category,
            String description,
            String version,
            String runtimeMode,
            String defaultModel,
            String toolTier,
            String allowedSkillsJson,
            String allowedMcpsJson,
            String guardMode,
            String sensitivityLevel,
            BigDecimal dailyBudgetUsd,
            BigDecimal monthlyBudgetUsd,
            String memoryPolicyCode
    ) {
    }

    public record CloneTemplateCommand(
            String profileCode,
            String deptId,
            String deptName,
            String requestedToolTier,
            BigDecimal requestedDailyBudgetUsd,
            BigDecimal requestedMonthlyBudgetUsd,
            String requestedGuardMode,
            String requestedSensitivityLevel,
            String requestedAllowedSkillsJson,
            String requestedAllowedMcpsJson
    ) {
    }
}
