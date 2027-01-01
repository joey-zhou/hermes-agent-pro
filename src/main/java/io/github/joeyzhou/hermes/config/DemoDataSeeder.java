package io.github.joeyzhou.hermes.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.github.joeyzhou.hermes.auth.Role;
import io.github.joeyzhou.hermes.auth.entity.HmsUser;
import io.github.joeyzhou.hermes.auth.mapper.HmsUserMapper;
import io.github.joeyzhou.hermes.catalog.entity.HmsProfileCatalogItem;
import io.github.joeyzhou.hermes.catalog.mapper.HmsProfileCatalogItemMapper;
import io.github.joeyzhou.hermes.common.SecretCrypto;
import io.github.joeyzhou.hermes.ledger.BudgetService;
import io.github.joeyzhou.hermes.memory.entity.HmsMemoryRoutingPolicy;
import io.github.joeyzhou.hermes.memory.mapper.HmsMemoryRoutingPolicyMapper;
import io.github.joeyzhou.hermes.runtime.ProfileEnvironmentSpec;
import io.github.joeyzhou.hermes.runtime.ProfilePoolManager;
import io.github.joeyzhou.hermes.runtime.RuntimeMode;
import io.github.joeyzhou.hermes.runtime.VirtualKeyProvisioner;
import io.github.joeyzhou.hermes.runtime.entity.HmsTenantProfile;
import io.github.joeyzhou.hermes.runtime.mapper.HmsTenantProfileMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 首次启动初始化 Finance / R&D 双部门隔离 Profile、受限代理 Virtual Key 与演示账号，便于开箱即用。
 */
@Component
public class DemoDataSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);

    private final HermesProperties properties;
    private final HmsTenantProfileMapper profileMapper;
    private final HmsUserMapper userMapper;
    private final ProfilePoolManager profilePoolManager;
    private final BudgetService budgetService;
    private final SecretCrypto secretCrypto;
    private final HmsMemoryRoutingPolicyMapper memoryPolicyMapper;
    private final HmsProfileCatalogItemMapper catalogMapper;

    public DemoDataSeeder(
            HermesProperties properties,
            HmsTenantProfileMapper profileMapper,
            HmsUserMapper userMapper,
            ProfilePoolManager profilePoolManager,
            BudgetService budgetService,
            SecretCrypto secretCrypto,
            HmsMemoryRoutingPolicyMapper memoryPolicyMapper,
            HmsProfileCatalogItemMapper catalogMapper
    ) {
        this.properties = properties;
        this.profileMapper = profileMapper;
        this.userMapper = userMapper;
        this.profilePoolManager = profilePoolManager;
        this.budgetService = budgetService;
        this.secretCrypto = secretCrypto;
        this.memoryPolicyMapper = memoryPolicyMapper;
        this.catalogMapper = catalogMapper;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!properties.getSecurity().isBootstrapDemoData()) {
            return;
        }
        HmsTenantProfile finance = ensureProfile(
                "acme", "finance", "财务部 Finance", "finance-core",
                properties.getRuntime().getDefaultFinanceEndpoint(), 8701,
                "[\"ledger-summary\",\"invoice-check\"]", "[\"erp-readonly\"]", "RESTRICTED"
        );
        HmsTenantProfile rnd = ensureProfile(
                "acme", "rnd", "研发部 R&D", "rnd-core",
                properties.getRuntime().getDefaultRndEndpoint(), 8702,
                "[\"code-review\",\"ci-logs\"]", "[\"git-readonly\",\"issue-tracker\"]", "CONFIDENTIAL"
        );

        ensureUser("usr-admin", "admin", "组织管理员 (Org Admin)", "acme", "finance", finance.getId(), Role.ORG_ADMIN);
        ensureUser("usr-fin-builder", "fin_builder", "财务构建者 (Builder)", "acme", "finance", finance.getId(), Role.BUILDER);
        ensureUser("usr-fin-alice", "fin_alice", "财务部 Alice", "acme", "finance", finance.getId(), Role.MEMBER);
        ensureUser("usr-rnd-bob", "rnd_bob", "研发部 Bob", "acme", "rnd", rnd.getId(), Role.MEMBER);

        seedMemoryPolicies();
        seedCatalogTemplates();

        log.info("Demo control plane ready: profiles=[{}, {}], users=4, memoryPolicies=4, catalogTemplates=4",
                finance.getProfileCode(), rnd.getProfileCode());
    }

    private HmsTenantProfile ensureProfile(
            String tenantId,
            String deptId,
            String deptName,
            String profileCode,
            String endpointUrl,
            int hostPort,
            String skillsJson,
            String mcpsJson,
            String sensitivityLevel
    ) {
        HmsTenantProfile existing = profileMapper.selectOne(new LambdaQueryWrapper<HmsTenantProfile>()
                .eq(HmsTenantProfile::getTenantId, tenantId)
                .eq(HmsTenantProfile::getProfileCode, profileCode));
        HmsTenantProfile profile;
        if (existing != null) {
            profile = existing;
            if (profile.getSensitivityLevel() == null || profile.getSensitivityLevel().isBlank()) {
                profile.setSensitivityLevel(sensitivityLevel);
                profileMapper.updateById(profile);
            }
        } else {
            profile = new HmsTenantProfile();
            profile.setTenantId(tenantId);
            profile.setDeptId(deptId);
            profile.setDeptName(deptName);
            profile.setProfileCode(profileCode);
            profile.setRuntimeMode(RuntimeMode.valueOf(properties.getRuntime().getMode()).name());
            profile.setEndpointUrl(endpointUrl);
            profile.setHostPort(hostPort);
            profile.setMountPath(profilePoolManager.resolveIsolatedDir(tenantId, profileCode).toString());
            profile.setApiTokenEnc(secretCrypto.encrypt("hp_rt_" + profileCode + "_local"));
            profile.setStatus("RUNNING");
            profile.setAllowedSkillsJson(skillsJson);
            profile.setAllowedMcpsJson(mcpsJson);
            profile.setDefaultModel("gpt-4o");
            profile.setSensitivityLevel(sensitivityLevel);
            profile.setCreatedAt(LocalDateTime.now());
            profile.setUpdatedAt(LocalDateTime.now());
            profileMapper.insert(profile);
        }

        VirtualKeyProvisioner.ProvisionedVirtualKey vk = budgetService.ensureProfileKey(
                tenantId, deptId, profile.getId(), profileCode,
                new BigDecimal("10.000000"), new BigDecimal("200.000000")
        );
        ProfileEnvironmentSpec spec = profilePoolManager.buildEnvironmentSpec(
                profile, vk.plaintextKey(), profilePoolManager.decryptApiToken(profile));
        profilePoolManager.materializeProfileDirectory(spec);
        return profile;
    }

    private void ensureUser(
            String userId,
            String username,
            String displayName,
            String tenantId,
            String deptId,
            Long profileId,
            Role role
    ) {
        HmsUser existing = userMapper.selectOne(new LambdaQueryWrapper<HmsUser>()
                .eq(HmsUser::getUsername, username));
        if (existing != null) {
            return;
        }
        HmsUser user = new HmsUser();
        user.setUserId(userId);
        user.setUsername(username);
        user.setDisplayName(displayName);
        user.setPasswordHash(secretCrypto.hashPassword("Demo@2026"));
        user.setTenantId(tenantId);
        user.setDeptId(deptId);
        user.setProfileId(profileId);
        user.setRole(role.name());
        user.setStatus("ACTIVE");
        user.setCreatedAt(LocalDateTime.now());
        user.setUpdatedAt(LocalDateTime.now());
        userMapper.insert(user);
    }

    private void seedMemoryPolicies() {
        ensureMemoryPolicy(
                "fin-restricted-pgvec", "finance", "RESTRICTED", "PGVECTOR",
                "postgresql://pgvector-fin.internal:5432/hermes_fin",
                "acme/finance/restricted", false, 10, "财务核心账目独占 PGVector 隔离库，禁止跨区读取"
        );
        ensureMemoryPolicy(
                "rnd-confidential-qdrant", "rnd", "CONFIDENTIAL", "QDRANT",
                "http://qdrant-rnd.internal:6333",
                "acme/rnd/confidential", false, 20, "研发代码与设计记忆独立 Qdrant 集合"
        );
        ensureMemoryPolicy(
                "org-internal-local", "*", "INTERNAL", "HERMES_LOCAL",
                null,
                "acme/shared/internal", false, 100, "默认部门内隔离本地 SQLite/MEMORY.md"
        );
        ensureMemoryPolicy(
                "org-public-mem0", "*", "PUBLIC", "MEM0",
                "http://mem0-pub.internal:8000",
                "acme/shared/public", true, 200, "公开制度与产品知识库，允许受控跨区只读"
        );
    }

    private void ensureMemoryPolicy(
            String policyCode,
            String deptId,
            String sensitivityLevel,
            String providerType,
            String endpointUrl,
            String namespace,
            boolean allowCrossZoneRead,
            int priority,
            String description
    ) {
        HmsMemoryRoutingPolicy existing = memoryPolicyMapper.selectOne(
                new LambdaQueryWrapper<HmsMemoryRoutingPolicy>()
                        .eq(HmsMemoryRoutingPolicy::getTenantId, "acme")
                        .eq(HmsMemoryRoutingPolicy::getPolicyCode, policyCode));
        if (existing != null) {
            return;
        }
        HmsMemoryRoutingPolicy policy = new HmsMemoryRoutingPolicy();
        policy.setPolicyCode(policyCode);
        policy.setTenantId("acme");
        policy.setDeptId(deptId);
        policy.setSensitivityLevel(sensitivityLevel);
        policy.setProviderType(providerType);
        policy.setEndpointUrl(endpointUrl);
        policy.setNamespace(namespace);
        policy.setAllowCrossZoneRead(allowCrossZoneRead);
        policy.setPriority(priority);
        policy.setEnabled(true);
        policy.setDescription(description);
        policy.setCreatedBy("usr-admin");
        policy.setCreatedAt(LocalDateTime.now());
        policy.setUpdatedAt(LocalDateTime.now());
        memoryPolicyMapper.insert(policy);
    }

    private void seedCatalogTemplates() {
        ensureCatalogTemplate(
                "fin-analyst-std", "财务分析标准模板", "finance",
                "预置只读账目核对技能、严格阻断护栏与 $5 日预算上限",
                "PUBLISHED", "RESTRICTED", "BLOCK", "RESTRICTED",
                "[\"ledger-summary\",\"invoice-check\"]", "[\"erp-readonly\"]",
                new BigDecimal("5.000000"), new BigDecimal("100.000000"), "fin-restricted-pgvec", "usr-admin"
        );
        ensureCatalogTemplate(
                "rnd-copilot-std", "研发协作标准模板", "engineering",
                "预置代码审查与 CI 日志查询能力，挂载研发独立 Qdrant 记忆库",
                "PUBLISHED", "STANDARD", "REQUIRE_APPROVAL", "CONFIDENTIAL",
                "[\"code-review\",\"ci-logs\"]", "[\"git-readonly\",\"issue-tracker\"]",
                new BigDecimal("10.000000"), new BigDecimal("200.000000"), "rnd-confidential-qdrant", "usr-admin"
        );
        ensureCatalogTemplate(
                "ops-incident-elevated", "运维应急排障模板", "operations",
                "含高权限排障工具，待管理员审核后方可在部门目录发布",
                "PENDING_REVIEW", "ELEVATED", "REQUIRE_APPROVAL", "CONFIDENTIAL",
                "[\"ci-logs\",\"runbook-check\"]", "[\"git-readonly\"]",
                new BigDecimal("15.000000"), new BigDecimal("300.000000"), "rnd-confidential-qdrant", null
        );
        ensureCatalogTemplate(
                "marketing-copy-draft", "市场文案草稿模板", "marketing",
                "面向公开产品物料撰写，草稿完善后提交审批上架",
                "DRAFT", "STANDARD", "REQUIRE_APPROVAL", "PUBLIC",
                "[\"copy-draft\"]", "[]",
                new BigDecimal("3.000000"), new BigDecimal("60.000000"), "org-public-mem0", null
        );
    }

    private void ensureCatalogTemplate(
            String templateCode,
            String displayName,
            String category,
            String description,
            String status,
            String toolTier,
            String guardMode,
            String sensitivityLevel,
            String skillsJson,
            String mcpsJson,
            BigDecimal dailyBudgetUsd,
            BigDecimal monthlyBudgetUsd,
            String memoryPolicyCode,
            String reviewedBy
    ) {
        HmsProfileCatalogItem existing = catalogMapper.selectOne(
                new LambdaQueryWrapper<HmsProfileCatalogItem>()
                        .eq(HmsProfileCatalogItem::getTenantId, "acme")
                        .eq(HmsProfileCatalogItem::getTemplateCode, templateCode));
        if (existing != null) {
            return;
        }
        HmsProfileCatalogItem item = new HmsProfileCatalogItem();
        item.setTemplateCode(templateCode);
        item.setTenantId("acme");
        item.setDisplayName(displayName);
        item.setCategory(category);
        item.setDescription(description);
        item.setVersion("1.0.0");
        item.setStatus(status);
        item.setRuntimeMode(RuntimeMode.PROCESS_PROFILE.name());
        item.setDefaultModel("gpt-4o");
        item.setToolTier(toolTier);
        item.setAllowedSkillsJson(skillsJson);
        item.setAllowedMcpsJson(mcpsJson);
        item.setGuardMode(guardMode);
        item.setSensitivityLevel(sensitivityLevel);
        item.setDailyBudgetUsd(dailyBudgetUsd);
        item.setMonthlyBudgetUsd(monthlyBudgetUsd);
        item.setMemoryPolicyCode(memoryPolicyCode);
        item.setSubmittedBy("usr-fin-builder");
        item.setReviewedBy(reviewedBy);
        item.setReviewedAt(reviewedBy != null ? LocalDateTime.now() : null);
        item.setCreatedAt(LocalDateTime.now());
        item.setUpdatedAt(LocalDateTime.now());
        catalogMapper.insert(item);
    }
}
