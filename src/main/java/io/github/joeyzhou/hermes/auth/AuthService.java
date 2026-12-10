package io.github.joeyzhou.hermes.auth;

import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.github.joeyzhou.hermes.audit.AuditEventRecord;
import io.github.joeyzhou.hermes.audit.AuditService;
import io.github.joeyzhou.hermes.auth.entity.HmsUser;
import io.github.joeyzhou.hermes.auth.mapper.HmsUserMapper;
import io.github.joeyzhou.hermes.common.ApiException;
import io.github.joeyzhou.hermes.common.SecretCrypto;
import io.github.joeyzhou.hermes.config.HermesProperties;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class AuthService {

    private final HmsUserMapper userMapper;
    private final SecretCrypto secretCrypto;
    private final AuditService auditService;
    private final HermesProperties properties;

    public AuthService(
            HmsUserMapper userMapper,
            SecretCrypto secretCrypto,
            AuditService auditService,
            HermesProperties properties
    ) {
        this.userMapper = userMapper;
        this.secretCrypto = secretCrypto;
        this.auditService = auditService;
        this.properties = properties;
    }

    public LoginResult login(String username, String password) {
        HmsUser user = userMapper.selectOne(new LambdaQueryWrapper<HmsUser>()
                .eq(HmsUser::getUsername, username.trim()));
        if (user == null || !secretCrypto.verifyPassword(password, user.getPasswordHash())) {
            throw ApiException.unauthorized("用户名或密码错误");
        }
        if (!"ACTIVE".equalsIgnoreCase(user.getStatus())) {
            throw ApiException.forbidden("当前账号已停用");
        }
        UserContext context = new UserContext(
                user.getUserId(),
                user.getUsername(),
                user.getDisplayName(),
                user.getTenantId(),
                user.getDeptId(),
                user.getProfileId(),
                Role.valueOf(user.getRole())
        );
        StpUtil.login(user.getUserId());
        StpUtil.getSession().set(AuthContextService.SESSION_USER_KEY, context);
        auditService.record(AuditEventRecord.simple(
                context.tenantId(),
                context.deptId(),
                context.userId(),
                context.profileId(),
                "AUTH_LOGIN",
                200,
                "用户 " + context.username() + " 登录控制面 (" + context.role() + ")"
        ));
        return new LoginResult(StpUtil.getTokenValue(), context);
    }

    public void logout(UserContext caller) {
        auditService.record(AuditEventRecord.simple(
                caller.tenantId(),
                caller.deptId(),
                caller.userId(),
                caller.profileId(),
                "AUTH_LOGOUT",
                200,
                "用户 " + caller.username() + " 退出登录"
        ));
        StpUtil.logout();
    }

    public List<DemoAccountView> listDemoAccounts() {
        if (!properties.getSecurity().isBootstrapDemoData()) {
            return List.of();
        }
        List<HmsUser> users = userMapper.selectList(new LambdaQueryWrapper<HmsUser>()
                .eq(HmsUser::getStatus, "ACTIVE")
                .orderByAsc(HmsUser::getId));
        return users.stream()
                .map(u -> new DemoAccountView(
                        u.getUsername(),
                        u.getDisplayName(),
                        u.getTenantId(),
                        u.getDeptId(),
                        u.getRole()
                ))
                .toList();
    }

    public record LoginResult(String token, UserContext user) {
    }

    public record DemoAccountView(
            String username,
            String displayName,
            String tenantId,
            String deptId,
            String role
    ) {
    }
}
