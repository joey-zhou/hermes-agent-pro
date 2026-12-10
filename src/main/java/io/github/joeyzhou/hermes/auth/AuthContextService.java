package io.github.joeyzhou.hermes.auth;

import cn.dev33.satoken.stp.StpUtil;
import io.github.joeyzhou.hermes.common.ApiException;
import java.util.Arrays;
import org.springframework.stereotype.Service;

/**
 * 统一租户、部门与角色越权校验入口，确保跨租户和跨部门访问被确定性拦截。
 */
@Service
public class AuthContextService {

    public static final String SESSION_USER_KEY = "hms_user_context";

    public UserContext currentUser() {
        if (!StpUtil.isLogin()) {
            throw ApiException.unauthorized("登录状态已失效，请重新登录");
        }
        Object raw = StpUtil.getSession().get(SESSION_USER_KEY);
        if (raw instanceof UserContext context) {
            return context;
        }
        throw ApiException.unauthorized("会话缺少租户上下文，请重新登录");
    }

    public void assertRole(UserContext caller, Role... allowedRoles) {
        boolean matched = Arrays.asList(allowedRoles).contains(caller.role());
        if (!matched) {
            throw ApiException.forbidden("当前角色 " + caller.role() + " 无权执行该操作");
        }
    }

    public void assertTenantAccess(UserContext caller, String targetTenantId) {
        if (targetTenantId == null || !caller.tenantId().equals(targetTenantId)) {
            throw ApiException.forbidden("禁止跨租户访问目标资源");
        }
    }

    public void assertDepartmentAccess(UserContext caller, String targetTenantId, String targetDeptId) {
        assertTenantAccess(caller, targetTenantId);
        if (caller.isOrgAdmin()) {
            return;
        }
        if (targetDeptId == null || !caller.deptId().equals(targetDeptId)) {
            throw ApiException.forbidden("禁止跨部门访问其他部门资源");
        }
    }

    public void assertProfileAccess(
            UserContext caller,
            String targetTenantId,
            String targetDeptId,
            Long targetProfileId
    ) {
        assertDepartmentAccess(caller, targetTenantId, targetDeptId);
        if (caller.role() == Role.MEMBER
                && caller.profileId() != null
                && targetProfileId != null
                && !caller.profileId().equals(targetProfileId)) {
            throw ApiException.forbidden("普通成员仅允许访问分配给本人的隔离 Profile");
        }
    }
}
