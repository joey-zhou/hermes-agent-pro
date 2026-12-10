package io.github.joeyzhou.hermes.auth;

import java.io.Serializable;

public record UserContext(
        String userId,
        String username,
        String displayName,
        String tenantId,
        String deptId,
        Long profileId,
        Role role
) implements Serializable {

    public boolean isOrgAdmin() {
        return role == Role.ORG_ADMIN;
    }

    public boolean isBuilderOrAdmin() {
        return role == Role.ORG_ADMIN || role == Role.BUILDER;
    }
}
