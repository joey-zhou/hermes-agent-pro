package io.github.joeyzhou.hermes.runtime;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.github.joeyzhou.hermes.audit.AuditEventRecord;
import io.github.joeyzhou.hermes.audit.AuditService;
import io.github.joeyzhou.hermes.auth.AuthContextService;
import io.github.joeyzhou.hermes.auth.Role;
import io.github.joeyzhou.hermes.auth.UserContext;
import io.github.joeyzhou.hermes.common.ApiException;
import io.github.joeyzhou.hermes.common.SecretCrypto;
import io.github.joeyzhou.hermes.config.HermesProperties;
import io.github.joeyzhou.hermes.runtime.entity.HmsTenantProfile;
import io.github.joeyzhou.hermes.runtime.mapper.HmsTenantProfileMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * 隔离 Hermes Profile 生命周期调度池，支持 PROCESS_PROFILE 与 DOCKER_CONTAINER 双模式。
 */
@Service
public class ProfilePoolManager {

    private static final Logger log = LoggerFactory.getLogger(ProfilePoolManager.class);
    private static final Pattern SAFE_SEGMENT = Pattern.compile("^[a-z0-9][a-z0-9_-]{0,62}$");

    private final HmsTenantProfileMapper profileMapper;
    private final HermesRuntimeAdapter runtimeAdapter;
    private final AuthContextService authContextService;
    private final AuditService auditService;
    private final SecretCrypto secretCrypto;
    private final HermesProperties properties;
    private final ObjectProvider<VirtualKeyProvisioner> virtualKeyProvisionerProvider;
    private final Map<Long, Process> managedProcesses = new ConcurrentHashMap<>();

    public ProfilePoolManager(
            HmsTenantProfileMapper profileMapper,
            HermesRuntimeAdapter runtimeAdapter,
            AuthContextService authContextService,
            AuditService auditService,
            SecretCrypto secretCrypto,
            HermesProperties properties,
            ObjectProvider<VirtualKeyProvisioner> virtualKeyProvisionerProvider
    ) {
        this.profileMapper = profileMapper;
        this.runtimeAdapter = runtimeAdapter;
        this.authContextService = authContextService;
        this.auditService = auditService;
        this.secretCrypto = secretCrypto;
        this.properties = properties;
        this.virtualKeyProvisionerProvider = virtualKeyProvisionerProvider;
    }

    public List<ProfileView> listProfiles(UserContext caller) {
        LambdaQueryWrapper<HmsTenantProfile> wrapper = new LambdaQueryWrapper<HmsTenantProfile>()
                .eq(HmsTenantProfile::getTenantId, caller.tenantId());
        if (!caller.isOrgAdmin()) {
            wrapper.eq(HmsTenantProfile::getDeptId, caller.deptId());
        }
        wrapper.orderByAsc(HmsTenantProfile::getId);
        return profileMapper.selectList(wrapper).stream()
                .map(this::toView)
                .toList();
    }

    public HmsTenantProfile getAuthorizedProfile(UserContext caller, Long profileId) {
        HmsTenantProfile profile = profileMapper.selectById(profileId);
        if (profile == null) {
            throw ApiException.notFound("目标 Profile 不存在: " + profileId);
        }
        authContextService.assertProfileAccess(
                caller, profile.getTenantId(), profile.getDeptId(), profile.getId());
        return profile;
    }

    public HmsTenantProfile resolveCallerDefaultProfile(UserContext caller) {
        if (caller.profileId() != null) {
            return getAuthorizedProfile(caller, caller.profileId());
        }
        HmsTenantProfile profile = profileMapper.selectOne(new LambdaQueryWrapper<HmsTenantProfile>()
                .eq(HmsTenantProfile::getTenantId, caller.tenantId())
                .eq(HmsTenantProfile::getDeptId, caller.deptId())
                .orderByAsc(HmsTenantProfile::getId)
                .last("LIMIT 1"));
        if (profile == null) {
            throw ApiException.notFound("当前部门尚未分配隔离 Hermes Profile");
        }
        return profile;
    }

    public ProfileView createProfile(UserContext caller, CreateProfileCommand cmd) {
        authContextService.assertRole(caller, Role.ORG_ADMIN, Role.BUILDER);
        String targetDeptId = caller.isOrgAdmin() ? cmd.deptId().trim().toLowerCase() : caller.deptId();
        return provisionProfileInternal(caller, targetDeptId, cmd, "INTERNAL", null);
    }

    public ProfileView provisionFromCatalog(
            UserContext caller,
            String targetDeptId,
            CreateProfileCommand cmd,
            String sensitivityLevel,
            String sourceTemplateCode
    ) {
        return provisionProfileInternal(caller, targetDeptId, cmd, sensitivityLevel, sourceTemplateCode);
    }

    private ProfileView provisionProfileInternal(
            UserContext caller,
            String targetDeptId,
            CreateProfileCommand cmd,
            String sensitivityLevel,
            String sourceTemplateCode
    ) {
        String profileCode = cmd.profileCode().trim().toLowerCase();
        validateIdentifier("tenantId", caller.tenantId());
        validateIdentifier("deptId", targetDeptId);
        validateIdentifier("profileCode", profileCode);

        long existingCount = profileMapper.selectCount(new LambdaQueryWrapper<HmsTenantProfile>()
                .eq(HmsTenantProfile::getTenantId, caller.tenantId()));
        if (existingCount >= properties.getRuntime().getMaxProfiles()) {
            throw ApiException.badRequest("PROFILE_LIMIT_REACHED", "已达到单租户最大 Profile 实例配额");
        }
        HmsTenantProfile duplicate = profileMapper.selectOne(new LambdaQueryWrapper<HmsTenantProfile>()
                .eq(HmsTenantProfile::getTenantId, caller.tenantId())
                .eq(HmsTenantProfile::getProfileCode, profileCode));
        if (duplicate != null) {
            throw ApiException.badRequest("PROFILE_EXISTS", "Profile 编码已存在: " + profileCode);
        }

        RuntimeMode mode = cmd.runtimeMode() != null
                ? cmd.runtimeMode()
                : RuntimeMode.valueOf(properties.getRuntime().getMode());
        int port = allocatePort(cmd.hostPort());
        Path isolatedDir = resolveIsolatedDir(caller.tenantId(), profileCode);
        String endpointUrl = (cmd.endpointUrl() != null && !cmd.endpointUrl().isBlank())
                ? cmd.endpointUrl().trim()
                : "http://127.0.0.1:" + port;
        String apiToken = secretCrypto.generateRandomToken("hp_rt_", 24);

        HmsTenantProfile profile = new HmsTenantProfile();
        profile.setTenantId(caller.tenantId());
        profile.setDeptId(targetDeptId);
        profile.setDeptName(cmd.deptName().trim());
        profile.setProfileCode(profileCode);
        profile.setRuntimeMode(mode.name());
        profile.setEndpointUrl(endpointUrl);
        profile.setHostPort(port);
        profile.setMountPath(isolatedDir.toString());
        profile.setApiTokenEnc(secretCrypto.encrypt(apiToken));
        profile.setStatus("STOPPED");
        profile.setAllowedSkillsJson(cmd.allowedSkillsJson() != null ? cmd.allowedSkillsJson() : "[]");
        profile.setAllowedMcpsJson(cmd.allowedMcpsJson() != null ? cmd.allowedMcpsJson() : "[]");
        profile.setDefaultModel(cmd.defaultModel() != null && !cmd.defaultModel().isBlank()
                ? cmd.defaultModel().trim() : "gpt-4o-mini");
        profile.setSensitivityLevel(sensitivityLevel != null && !sensitivityLevel.isBlank()
                ? sensitivityLevel : "INTERNAL");
        profile.setSourceTemplateCode(sourceTemplateCode);
        profile.setCreatedAt(LocalDateTime.now());
        profile.setUpdatedAt(LocalDateTime.now());
        profileMapper.insert(profile);

        VirtualKeyProvisioner provisioner = virtualKeyProvisionerProvider != null
                ? virtualKeyProvisionerProvider.getIfAvailable() : null;
        String scopedKey = "";
        if (provisioner != null) {
            BigDecimal daily = cmd.dailyBudgetUsd() != null ? cmd.dailyBudgetUsd() : new BigDecimal("10.000000");
            BigDecimal monthly = cmd.monthlyBudgetUsd() != null ? cmd.monthlyBudgetUsd() : new BigDecimal("200.000000");
            scopedKey = provisioner.ensureProfileKey(
                    profile.getTenantId(), profile.getDeptId(), profile.getId(), profile.getProfileCode(), daily, monthly
            ).plaintextKey();
        }

        ProfileEnvironmentSpec spec = buildEnvironmentSpec(profile, scopedKey, apiToken);
        materializeProfileDirectory(spec);

        if (auditService != null) {
            auditService.record(AuditEventRecord.simple(
                    caller.tenantId(), targetDeptId, caller.userId(), profile.getId(),
                    "PROFILE_CREATED", 200,
                    "创建隔离 Profile " + profileCode + " (" + mode + ")"
            ));
        }
        return toView(profile);
    }

    public ProfileView startProfile(UserContext caller, Long profileId) {
        authContextService.assertRole(caller, Role.ORG_ADMIN, Role.BUILDER);
        HmsTenantProfile profile = getAuthorizedProfile(caller, profileId);
        String apiToken = decryptApiToken(profile);
        String virtualKey = resolveScopedVirtualKey(profile);

        ProfileEnvironmentSpec spec = buildEnvironmentSpec(profile, virtualKey, apiToken);
        materializeProfileDirectory(spec);

        // 若目标实例已由编排栈（如 Docker Compose）拉起并可探活，则直接纳管避免重复启进程。
        HermesRuntimeAdapter.RuntimeHealth existingHealth = runtimeAdapter.healthCheck(profile, apiToken);
        if (existingHealth.healthy()) {
            profile.setStatus("RUNNING");
            profile.setUpdatedAt(LocalDateTime.now());
            profileMapper.updateById(profile);
            auditService.record(AuditEventRecord.simple(
                    caller.tenantId(), profile.getDeptId(), caller.userId(), profile.getId(),
                    "PROFILE_STARTED", 200,
                    "纳管并激活隔离实例 " + profile.getProfileCode()
            ));
            return toView(profile);
        }

        RuntimeMode mode = RuntimeMode.valueOf(profile.getRuntimeMode());
        if (mode == RuntimeMode.DOCKER_CONTAINER) {
            launchDockerContainer(profile, spec);
        } else {
            launchLocalProcess(profile, spec);
        }
        profile.setUpdatedAt(LocalDateTime.now());
        profileMapper.updateById(profile);

        auditService.record(AuditEventRecord.simple(
                caller.tenantId(), profile.getDeptId(), caller.userId(), profile.getId(),
                "PROFILE_STARTED", 200,
                "启动隔离实例 " + profile.getProfileCode() + " -> " + profile.getStatus()
        ));
        return toView(profile);
    }

    public ProfileView stopProfile(UserContext caller, Long profileId) {
        authContextService.assertRole(caller, Role.ORG_ADMIN, Role.BUILDER);
        HmsTenantProfile profile = getAuthorizedProfile(caller, profileId);

        Process proc = managedProcesses.remove(profileId);
        if (proc != null && proc.isAlive()) {
            proc.destroy();
        }
        if (RuntimeMode.DOCKER_CONTAINER.name().equals(profile.getRuntimeMode())
                && profile.getContainerId() != null && !profile.getContainerId().isBlank()) {
            runCommandQuietly(List.of("docker", "rm", "-f", profile.getContainerId()));
            profile.setContainerId(null);
        }
        profile.setStatus("STOPPED");
        profile.setUpdatedAt(LocalDateTime.now());
        profileMapper.updateById(profile);

        auditService.record(AuditEventRecord.simple(
                caller.tenantId(), profile.getDeptId(), caller.userId(), profile.getId(),
                "PROFILE_STOPPED", 200,
                "停止隔离实例 " + profile.getProfileCode()
        ));
        return toView(profile);
    }

    public HermesRuntimeAdapter.RuntimeHealth probeHealth(UserContext caller, Long profileId) {
        HmsTenantProfile profile = getAuthorizedProfile(caller, profileId);
        HermesRuntimeAdapter.RuntimeHealth health = runtimeAdapter.healthCheck(profile, decryptApiToken(profile));
        String nextStatus = health.healthy() ? "RUNNING" : "STOPPED";
        if (!nextStatus.equals(profile.getStatus())) {
            profile.setStatus(nextStatus);
            profile.setUpdatedAt(LocalDateTime.now());
            profileMapper.updateById(profile);
        }
        return health;
    }

    public String decryptApiToken(HmsTenantProfile profile) {
        return secretCrypto.decrypt(profile.getApiTokenEnc());
    }

    /**
     * 构造零真实上游密钥暴露的隔离环境快照：容器与进程只能看到控制面代理地址和受限 Virtual Key。
     */
    public ProfileEnvironmentSpec buildEnvironmentSpec(
            HmsTenantProfile profile,
            String scopedVirtualKey,
            String profileApiToken
    ) {
        Path profileDir = resolveIsolatedDir(profile.getTenantId(), profile.getProfileCode());
        String proxyBase = properties.getRuntime().getControlPlaneProxyUrl();
        String proxyUrl = proxyBase.endsWith("/") ? proxyBase.substring(0, proxyBase.length() - 1) : proxyBase;
        boolean dockerMode = RuntimeMode.DOCKER_CONTAINER.name().equals(profile.getRuntimeMode());
        String hermesHome = dockerMode ? "/opt/data" : profileDir.toString();

        Map<String, String> env = new LinkedHashMap<>();
        env.put("HERMES_HOME", hermesHome);
        env.put("HERMES_TENANT_ID", profile.getTenantId());
        env.put("HERMES_DEPT_ID", profile.getDeptId());
        env.put("HERMES_PROFILE_CODE", profile.getProfileCode());
        env.put("API_SERVER_ENABLED", "true");
        // 上游 Hermes v1.1.2 容器默认只监听 127.0.0.1，跨容器通信必须显式绑定 0.0.0.0。
        env.put("API_SERVER_HOST", dockerMode ? "0.0.0.0" : "127.0.0.1");
        env.put("API_SERVER_PORT", String.valueOf(dockerMode ? 8642 : profile.getHostPort()));
        env.put("API_SERVER_KEY", profileApiToken == null ? "" : profileApiToken);
        env.put("OPENAI_BASE_URL", proxyUrl);
        env.put("OPENAI_API_KEY", scopedVirtualKey == null ? "" : scopedVirtualKey);
        env.put("ANTHROPIC_BASE_URL", proxyUrl);
        env.put("ANTHROPIC_API_KEY", scopedVirtualKey == null ? "" : scopedVirtualKey);
        String sensitivity = profile.getSensitivityLevel() != null && !profile.getSensitivityLevel().isBlank()
                ? profile.getSensitivityLevel() : "INTERNAL";

        String configYaml = """
                model:
                  provider: custom
                  default: %s
                  base_url: %s
                  api_mode: chat_completions
                memory:
                  isolated_profile: %s
                  tenant_id: %s
                  dept_id: %s
                  sensitivity_level: %s
                  multi_provider_routing: true
                api_server:
                  enabled: true
                  host: %s
                  port: %d
                goals:
                  max_turns: 40
                display:
                  prompt_suggestions: false
                """.formatted(
                profile.getDefaultModel() != null ? profile.getDefaultModel() : "gpt-4o-mini",
                proxyUrl,
                profile.getProfileCode(),
                profile.getTenantId(),
                profile.getDeptId(),
                sensitivity,
                dockerMode ? "0.0.0.0" : "127.0.0.1",
                dockerMode ? 8642 : profile.getHostPort()
        );

        String containerName = "hermes-" + profile.getTenantId() + "-" + profile.getProfileCode();
        List<String> dockerCmd = new ArrayList<>();
        dockerCmd.addAll(List.of(
                "docker", "run", "-d",
                "--name", containerName,
                "--restart", "unless-stopped",
                "--network", properties.getRuntime().getDockerNetwork(),
                "-p", profile.getHostPort() + ":8642",
                "-v", profileDir.toAbsolutePath() + ":/opt/data"
        ));
        for (Map.Entry<String, String> entry : env.entrySet()) {
            dockerCmd.add("-e");
            dockerCmd.add(entry.getKey() + "=" + entry.getValue());
        }
        dockerCmd.add(properties.getRuntime().getDockerImage());
        dockerCmd.add("gateway");
        dockerCmd.add("run");

        return new ProfileEnvironmentSpec(profileDir, Map.copyOf(env), configYaml, List.copyOf(dockerCmd));
    }

    public void materializeProfileDirectory(ProfileEnvironmentSpec spec) {
        try {
            Path dir = spec.profileDir();
            Path memoriesDir = Files.createDirectories(dir.resolve("memories"));
            Path workspaceDir = Files.createDirectories(dir.resolve("workspace"));
            Path skillsDir = Files.createDirectories(dir.resolve("skills"));
            // 上游 Hermes v1.1.2 容器以非 root UID(1000) 同步内置技能与状态，开放共享卷目录写权限避免 EACCES。
            ensureSharedWritable(dir);
            ensureSharedWritable(memoriesDir);
            ensureSharedWritable(workspaceDir);
            ensureSharedWritable(skillsDir);

            StringBuilder envFile = new StringBuilder();
            for (Map.Entry<String, String> entry : spec.environment().entrySet()) {
                // HERMES_HOME 仅应由容器/进程启动环境注入，避免上游 dotenv 告警。
                if ("HERMES_HOME".equals(entry.getKey())) {
                    continue;
                }
                envFile.append(entry.getKey()).append('=').append(entry.getValue()).append('\n');
            }
            Files.writeString(dir.resolve(".env"), envFile.toString(), StandardCharsets.UTF_8);
            Files.writeString(dir.resolve("config.yaml"), spec.configYaml(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to materialize isolated profile directory", ex);
        }
    }

    private static void ensureSharedWritable(Path path) {
        try {
            Set<PosixFilePermission> perms = PosixFilePermissions.fromString("rwxrwxrwx");
            Files.setPosixFilePermissions(path, perms);
        } catch (UnsupportedOperationException | IOException ignored) {
            // Windows NTFS 或非 POSIX 挂载卷忽略权限调整
        }
    }

    public Path resolveIsolatedDir(String tenantId, String profileCode) {
        validateIdentifier("tenantId", tenantId);
        validateIdentifier("profileCode", profileCode);
        Path root = Path.of(properties.getRuntime().getProfileRootDir()).toAbsolutePath().normalize();
        Path resolved = root.resolve(tenantId).resolve(profileCode).normalize();
        if (!resolved.startsWith(root)) {
            throw ApiException.badRequest("INVALID_PATH", "检测到非法路径穿越，已拒绝访问");
        }
        return resolved;
    }

    private void launchLocalProcess(HmsTenantProfile profile, ProfileEnvironmentSpec spec) {
        String hermesCommand = properties.getRuntime().getHermesCommand();
        if (hermesCommand == null || hermesCommand.isBlank()) {
            // 未配置本机 hermes CLI 时保留受控初始化目录，等待外部 sidecar/容器接入。
            profile.setStatus("STOPPED");
            return;
        }
        try {
            ProcessBuilder pb = new ProcessBuilder(hermesCommand, "gateway", "run");
            pb.directory(spec.profileDir().toFile());
            // 清空宿主机环境变量，杜绝真实上游 API Key 或数据库密码泄漏到子进程。
            Map<String, String> cleanEnv = pb.environment();
            String systemPath = cleanEnv.getOrDefault("PATH", cleanEnv.getOrDefault("Path", ""));
            cleanEnv.clear();
            if (!systemPath.isBlank()) {
                cleanEnv.put("PATH", systemPath);
            }
            cleanEnv.putAll(spec.environment());
            Process process = pb.start();
            managedProcesses.put(profile.getId(), process);
            profile.setStatus("RUNNING");
        } catch (IOException ex) {
            log.error("Failed to start local Hermes process profile={}", profile.getProfileCode(), ex);
            profile.setStatus("ERROR");
        }
    }

    private void launchDockerContainer(HmsTenantProfile profile, ProfileEnvironmentSpec spec) {
        try {
            ProcessBuilder pb = new ProcessBuilder(spec.dockerRunCommand());
            Process process = pb.start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            boolean finished = process.waitFor(20, TimeUnit.SECONDS);
            if (finished && process.exitValue() == 0 && !output.isBlank()) {
                profile.setContainerId(output.length() > 64 ? output.substring(0, 64) : output);
                profile.setStatus("RUNNING");
            } else {
                profile.setStatus("ERROR");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            profile.setStatus("ERROR");
        } catch (IOException ex) {
            log.error("Failed to launch Docker Hermes container profile={}", profile.getProfileCode(), ex);
            profile.setStatus("ERROR");
        }
    }

    private void runCommandQuietly(List<String> command) {
        try {
            Process p = new ProcessBuilder(command).start();
            p.waitFor(10, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (IOException ex) {
            log.debug("Quiet command failed: {}", ex.getMessage());
        }
    }

    private String resolveScopedVirtualKey(HmsTenantProfile profile) {
        VirtualKeyProvisioner provisioner = virtualKeyProvisionerProvider.getIfAvailable();
        if (provisioner == null) {
            return "";
        }
        String existing = provisioner.resolvePlainKeyForProfile(profile.getId());
        if (existing != null && !existing.isBlank()) {
            return existing;
        }
        return provisioner.ensureProfileKey(
                profile.getTenantId(),
                profile.getDeptId(),
                profile.getId(),
                profile.getProfileCode(),
                new BigDecimal("10.000000"),
                new BigDecimal("200.000000")
        ).plaintextKey();
    }

    private int allocatePort(Integer requestedPort) {
        if (requestedPort != null && requestedPort >= 1024 && requestedPort <= 65535) {
            return requestedPort;
        }
        List<HmsTenantProfile> all = profileMapper.selectList(null);
        int maxPort = properties.getRuntime().getPortRangeStart();
        for (HmsTenantProfile p : all) {
            if (p.getHostPort() != null && p.getHostPort() >= maxPort) {
                maxPort = p.getHostPort() + 1;
            }
        }
        return maxPort;
    }

    private void validateIdentifier(String field, String value) {
        if (value == null || !SAFE_SEGMENT.matcher(value).matches()) {
            throw ApiException.badRequest("INVALID_IDENTIFIER", field + " 仅允许小写字母、数字、中划线和下划线");
        }
    }

    private ProfileView toView(HmsTenantProfile p) {
        return new ProfileView(
                p.getId(),
                p.getTenantId(),
                p.getDeptId(),
                p.getDeptName(),
                p.getProfileCode(),
                p.getRuntimeMode(),
                p.getContainerId(),
                p.getEndpointUrl(),
                p.getHostPort(),
                p.getMountPath(),
                p.getStatus(),
                p.getAllowedSkillsJson(),
                p.getAllowedMcpsJson(),
                p.getDefaultModel(),
                p.getSensitivityLevel() != null ? p.getSensitivityLevel() : "INTERNAL",
                p.getSourceTemplateCode(),
                p.getCreatedAt(),
                p.getUpdatedAt()
        );
    }

    public record CreateProfileCommand(
            String deptId,
            String deptName,
            String profileCode,
            RuntimeMode runtimeMode,
            String endpointUrl,
            Integer hostPort,
            String allowedSkillsJson,
            String allowedMcpsJson,
            String defaultModel,
            BigDecimal dailyBudgetUsd,
            BigDecimal monthlyBudgetUsd
    ) {
    }

    public record ProfileView(
            Long id,
            String tenantId,
            String deptId,
            String deptName,
            String profileCode,
            String runtimeMode,
            String containerId,
            String endpointUrl,
            Integer hostPort,
            String mountPath,
            String status,
            String allowedSkillsJson,
            String allowedMcpsJson,
            String defaultModel,
            String sensitivityLevel,
            String sourceTemplateCode,
            LocalDateTime createdAt,
            LocalDateTime updatedAt
    ) {
    }
}
