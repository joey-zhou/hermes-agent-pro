-- Hermes Agent Pro v1 Control Plane Schema

CREATE TABLE IF NOT EXISTS hms_tenant_profile (
    id                  BIGINT          NOT NULL AUTO_INCREMENT PRIMARY KEY,
    tenant_id           VARCHAR(64)     NOT NULL,
    dept_id             VARCHAR(64)     NOT NULL,
    dept_name           VARCHAR(128)    NOT NULL,
    profile_code        VARCHAR(128)    NOT NULL,
    runtime_mode        VARCHAR(32)     NOT NULL DEFAULT 'PROCESS_PROFILE',
    container_id        VARCHAR(128)    NULL,
    endpoint_url        VARCHAR(255)    NOT NULL,
    host_port           INT             NOT NULL,
    mount_path          VARCHAR(512)    NOT NULL,
    api_token_enc       TEXT            NULL,
    status              VARCHAR(32)     NOT NULL DEFAULT 'STOPPED',
    allowed_skills_json TEXT            NULL,
    allowed_mcps_json   TEXT            NULL,
    default_model       VARCHAR(128)    NOT NULL DEFAULT 'gpt-4o-mini',
    created_at          TIMESTAMP       NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMP       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_tenant_profile_code (tenant_id, profile_code),
    KEY idx_tenant_dept (tenant_id, dept_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS hms_virtual_key (
    id                  BIGINT          NOT NULL AUTO_INCREMENT PRIMARY KEY,
    tenant_id           VARCHAR(64)     NOT NULL,
    dept_id             VARCHAR(64)     NOT NULL,
    profile_id          BIGINT          NOT NULL,
    key_name            VARCHAR(128)    NOT NULL,
    key_prefix          VARCHAR(32)     NOT NULL,
    key_hash            VARCHAR(64)     NOT NULL,
    key_cipher          TEXT            NOT NULL,
    daily_budget_usd    DECIMAL(14, 6)  NOT NULL DEFAULT 10.000000,
    monthly_budget_usd  DECIMAL(14, 6)  NOT NULL DEFAULT 200.000000,
    daily_budget_cny    DECIMAL(14, 6)  NOT NULL DEFAULT 72.000000,
    monthly_budget_cny  DECIMAL(14, 6)  NOT NULL DEFAULT 1440.000000,
    soft_alert_ratio    DECIMAL(5, 4)   NOT NULL DEFAULT 0.8000,
    currency            VARCHAR(8)      NOT NULL DEFAULT 'USD',
    status              VARCHAR(32)     NOT NULL DEFAULT 'ACTIVE',
    created_at          TIMESTAMP       NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMP       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_virtual_key_hash (key_hash),
    KEY idx_vk_tenant_dept (tenant_id, dept_id),
    KEY idx_vk_profile (profile_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS hms_approval_ticket (
    ticket_id           VARCHAR(64)     NOT NULL PRIMARY KEY,
    tenant_id           VARCHAR(64)     NOT NULL,
    dept_id             VARCHAR(64)     NOT NULL,
    profile_id          BIGINT          NOT NULL,
    requester_user_id   VARCHAR(64)     NOT NULL,
    tool_name           VARCHAR(128)    NOT NULL,
    args_json           TEXT            NOT NULL,
    risk_level          VARCHAR(32)     NOT NULL DEFAULT 'HIGH',
    risk_reason         VARCHAR(512)    NULL,
    status              VARCHAR(32)     NOT NULL DEFAULT 'PENDING',
    reviewer_id         VARCHAR(64)     NULL,
    review_comment      VARCHAR(512)    NULL,
    created_at          TIMESTAMP       NOT NULL DEFAULT CURRENT_TIMESTAMP,
    reviewed_at         TIMESTAMP       NULL,
    expires_at          TIMESTAMP       NULL,
    KEY idx_approval_tenant_status (tenant_id, status, created_at),
    KEY idx_approval_profile (profile_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS hms_audit_event (
    id                  BIGINT          NOT NULL AUTO_INCREMENT PRIMARY KEY,
    event_id            VARCHAR(64)     NOT NULL,
    tenant_id           VARCHAR(64)     NOT NULL,
    dept_id             VARCHAR(64)     NULL,
    user_id             VARCHAR(64)     NULL,
    profile_id          BIGINT          NULL,
    event_type          VARCHAR(64)     NOT NULL,
    model               VARCHAR(128)    NULL,
    prompt_tokens       INT             NOT NULL DEFAULT 0,
    completion_tokens   INT             NOT NULL DEFAULT 0,
    total_tokens        INT             NOT NULL DEFAULT 0,
    cost_usd            DECIMAL(14, 6)  NOT NULL DEFAULT 0.000000,
    cost_cny            DECIMAL(14, 6)  NOT NULL DEFAULT 0.000000,
    guard_verdict       VARCHAR(32)     NOT NULL DEFAULT 'ALLOW',
    approval_ticket_id  VARCHAR(64)     NULL,
    http_status         INT             NOT NULL DEFAULT 200,
    latency_ms          BIGINT          NOT NULL DEFAULT 0,
    summary             VARCHAR(512)    NULL,
    detail_json         TEXT            NULL,
    created_at          TIMESTAMP       NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_audit_event_id (event_id),
    KEY idx_audit_tenant_time (tenant_id, created_at),
    KEY idx_audit_profile_time (profile_id, created_at),
    KEY idx_audit_type (event_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS hms_user (
    id                  BIGINT          NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id             VARCHAR(64)     NOT NULL,
    username            VARCHAR(64)     NOT NULL,
    display_name        VARCHAR(128)    NOT NULL,
    password_hash       VARCHAR(128)    NOT NULL,
    tenant_id           VARCHAR(64)     NOT NULL,
    dept_id             VARCHAR(64)     NOT NULL,
    profile_id          BIGINT          NULL,
    role                VARCHAR(32)     NOT NULL DEFAULT 'MEMBER',
    status              VARCHAR(32)     NOT NULL DEFAULT 'ACTIVE',
    created_at          TIMESTAMP       NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMP       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_hms_user_username (username),
    UNIQUE KEY uk_hms_user_uid (user_id),
    KEY idx_hms_user_tenant_dept (tenant_id, dept_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS hms_usage_ledger (
    id                  BIGINT          NOT NULL AUTO_INCREMENT PRIMARY KEY,
    request_id          VARCHAR(64)     NOT NULL,
    tenant_id           VARCHAR(64)     NOT NULL,
    dept_id             VARCHAR(64)     NOT NULL,
    profile_id          BIGINT          NOT NULL,
    virtual_key_id      BIGINT          NOT NULL,
    user_id             VARCHAR(64)     NULL,
    provider            VARCHAR(32)     NOT NULL,
    model               VARCHAR(128)    NOT NULL,
    prompt_tokens       INT             NOT NULL DEFAULT 0,
    completion_tokens   INT             NOT NULL DEFAULT 0,
    total_tokens        INT             NOT NULL DEFAULT 0,
    cost_usd            DECIMAL(14, 6)  NOT NULL DEFAULT 0.000000,
    cost_cny            DECIMAL(14, 6)  NOT NULL DEFAULT 0.000000,
    status              VARCHAR(32)     NOT NULL DEFAULT 'COMPLETED',
    latency_ms          BIGINT          NOT NULL DEFAULT 0,
    created_at          TIMESTAMP       NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_usage_request_id (request_id),
    KEY idx_usage_tenant_dept_time (tenant_id, dept_id, created_at),
    KEY idx_usage_vk_time (virtual_key_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS hms_upstream_provider (
    id                  BIGINT          NOT NULL AUTO_INCREMENT PRIMARY KEY,
    provider_code       VARCHAR(64)     NOT NULL,
    protocol            VARCHAR(32)     NOT NULL DEFAULT 'OPENAI',
    base_url            VARCHAR(255)    NOT NULL,
    api_key_cipher      TEXT            NULL,
    default_model       VARCHAR(128)    NOT NULL,
    enabled             TINYINT(1)      NOT NULL DEFAULT 1,
    created_at          TIMESTAMP       NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMP       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_provider_code (provider_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
