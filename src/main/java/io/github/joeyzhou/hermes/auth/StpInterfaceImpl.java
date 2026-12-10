package io.github.joeyzhou.hermes.auth;

import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpInterface;
import cn.dev33.satoken.stp.StpUtil;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class StpInterfaceImpl implements StpInterface {

    @Override
    public List<String> getPermissionList(Object loginId, String loginType) {
        UserContext context = resolveContext(loginId);
        if (context == null) {
            return List.of();
        }
        return switch (context.role()) {
            case ORG_ADMIN -> List.of(
                    "profile:read", "profile:write",
                    "budget:read", "budget:write",
                    "audit:read", "approval:review", "chat:invoke"
            );
            case BUILDER -> List.of(
                    "profile:read", "profile:write",
                    "budget:read", "audit:read", "chat:invoke"
            );
            case MEMBER -> List.of("profile:read", "audit:read", "chat:invoke");
        };
    }

    @Override
    public List<String> getRoleList(Object loginId, String loginType) {
        UserContext context = resolveContext(loginId);
        return context == null ? List.of() : List.of(context.role().name());
    }

    private UserContext resolveContext(Object loginId) {
        SaSession session = StpUtil.getSessionByLoginId(loginId, false);
        if (session == null) {
            return null;
        }
        Object raw = session.get(AuthContextService.SESSION_USER_KEY);
        return raw instanceof UserContext context ? context : null;
    }
}
