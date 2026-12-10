package io.github.joeyzhou.hermes.guard;

public enum GuardVerdict {
    ALLOW,
    AUDIT_FLAGGED,
    SELF_CONFIRM,
    REQUIRE_APPROVAL,
    BLOCK
}
