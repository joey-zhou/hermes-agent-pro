-- Hermes Agent Pro v0.3.0: Multi-provider memory routing policies & internal profile catalog

ALTER TABLE hms_tenant_profile
    ADD COLUMN sensitivity_level VARCHAR(32) NOT NULL DEFAULT 'INTERNAL';

ALTER TABLE hms_tenant_profile
    ADD COLUMN source_template_code VARCHAR(64) NULL;

CREATE TABLE IF NOT EXISTS hms_memory_routing_policy (
    id                      BIGINT          NOT NULL AUTO_INCREMENT PRIMARY KEY,
    policy_code             VARCHAR(64)     NOT NULL,
    tenant_id               VARCHAR(64)     NOT NULL,
    dept_id                 VARCHAR(64)     NOT NULL,
    sensitivity_level       VARCHAR(32)     NOT NULL DEFAULT 'INTERNAL',
    provider_type           VARCHAR(32)     NOT NULL,
    endpoint_url            VARCHAR(255)    NULL,
    namespace               VARCHAR(128)    NOT NULL,
    allow_cross_zone_read   TINYINT(1)      NOT NULL DEFAULT 0,
    priority                INT             NOT NULL DEFAULT 100,
    enabled                 TINYINT(1)      NOT NULL DEFAULT 1,
    description             VARCHAR(255)    NULL,
    created_by              VARCHAR(64)     NULL,
    created_at              TIMESTAMP       NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at              TIMESTAMP       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_mem_policy_tenant_code (tenant_id, policy_code),
    KEY idx_mem_policy_match (tenant_id, dept_id, sensitivity_level, enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS hms_profile_catalog_item (
    id                      BIGINT          NOT NULL AUTO_INCREMENT PRIMARY KEY,
    template_code           VARCHAR(64)     NOT NULL,
    tenant_id               VARCHAR(64)     NOT NULL,
    display_name            VARCHAR(128)    NOT NULL,
    category                VARCHAR(64)     NOT NULL DEFAULT 'general',
    description             VARCHAR(512)    NULL,
    version                 VARCHAR(32)     NOT NULL DEFAULT '1.0.0',
    status                  VARCHAR(32)     NOT NULL DEFAULT 'DRAFT',
    runtime_mode            VARCHAR(32)     NOT NULL DEFAULT 'PROCESS_PROFILE',
    default_model           VARCHAR(128)    NOT NULL DEFAULT 'gpt-4o-mini',
    tool_tier               VARCHAR(32)     NOT NULL DEFAULT 'STANDARD',
    allowed_skills_json     TEXT            NULL,
    allowed_mcps_json       TEXT            NULL,
    guard_mode              VARCHAR(32)     NOT NULL DEFAULT 'REQUIRE_APPROVAL',
    sensitivity_level       VARCHAR(32)     NOT NULL DEFAULT 'INTERNAL',
    daily_budget_usd        DECIMAL(14, 6)  NOT NULL DEFAULT 5.000000,
    monthly_budget_usd      DECIMAL(14, 6)  NOT NULL DEFAULT 100.000000,
    memory_policy_code      VARCHAR(64)     NULL,
    submitted_by            VARCHAR(64)     NULL,
    reviewed_by             VARCHAR(64)     NULL,
    review_comment          VARCHAR(512)    NULL,
    reviewed_at             TIMESTAMP       NULL,
    created_at              TIMESTAMP       NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at              TIMESTAMP       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_catalog_tenant_code (tenant_id, template_code),
    KEY idx_catalog_tenant_status (tenant_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
