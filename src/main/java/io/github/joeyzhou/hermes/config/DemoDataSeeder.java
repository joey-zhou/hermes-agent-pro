package io.github.joeyzhou.hermes.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.github.joeyzhou.hermes.auth.Role;
import io.github.joeyzhou.hermes.auth.entity.HmsUser;
import io.github.joeyzhou.hermes.auth.mapper.HmsUserMapper;
import io.github.joeyzhou.hermes.common.SecretCrypto;
import io.github.joeyzhou.hermes.ledger.BudgetService;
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

    public DemoDataSeeder(
            HermesProperties properties,
            HmsTenantProfileMapper profileMapper,
            HmsUserMapper userMapper,
            ProfilePoolManager profilePoolManager,
            BudgetService budgetService,
            SecretCrypto secretCrypto
    ) {
        this.properties = properties;
        this.profileMapper = profileMapper;
        this.userMapper = userMapper;
        this.profilePoolManager = profilePoolManager;
        this.budgetService = budgetService;
        this.secretCrypto = secretCrypto;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!properties.getSecurity().isBootstrapDemoData()) {
            return;
        }
        HmsTenantProfile finance = ensureProfile(
                "acme", "finance", "财务部 Finance", "finance-core",
                properties.getRuntime().getDefaultFinanceEndpoint(), 8701,
                "[\"ledger-summary\",\"invoice-check\"]", "[\"erp-readonly\"]"
        );
        HmsTenantProfile rnd = ensureProfile(
                "acme", "rnd", "研发部 R&D", "rnd-core",
                properties.getRuntime().getDefaultRndEndpoint(), 8702,
                "[\"code-review\",\"ci-logs\"]", "[\"git-readonly\",\"issue-tracker\"]"
        );

        ensureUser("usr-admin", "admin", "组织管理员 (Org Admin)", "acme", "finance", finance.getId(), Role.ORG_ADMIN);
        ensureUser("usr-fin-builder", "fin_builder", "财务构建者 (Builder)", "acme", "finance", finance.getId(), Role.BUILDER);
        ensureUser("usr-fin-alice", "fin_alice", "财务部 Alice", "acme", "finance", finance.getId(), Role.MEMBER);
        ensureUser("usr-rnd-bob", "rnd_bob", "研发部 Bob", "acme", "rnd", rnd.getId(), Role.MEMBER);

        log.info("Demo control plane ready: profiles=[{}, {}], users=4", finance.getProfileCode(), rnd.getProfileCode());
    }

    private HmsTenantProfile ensureProfile(
            String tenantId,
            String deptId,
            String deptName,
            String profileCode,
            String endpointUrl,
            int hostPort,
            String skillsJson,
            String mcpsJson
    ) {
        HmsTenantProfile existing = profileMapper.selectOne(new LambdaQueryWrapper<HmsTenantProfile>()
                .eq(HmsTenantProfile::getTenantId, tenantId)
                .eq(HmsTenantProfile::getProfileCode, profileCode));
        HmsTenantProfile profile;
        if (existing != null) {
            profile = existing;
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
}
