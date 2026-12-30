-- NEXUS INTELLIGENCE V3 — Control Plane Schema
-- Developer: Xentury Solutions <info@xenturysolutions.com>

CREATE TABLE IF NOT EXISTS nx_organization (
    id              VARCHAR(64) PRIMARY KEY,
    slug            VARCHAR(80) NOT NULL UNIQUE,
    name            VARCHAR(200) NOT NULL,
    sector          VARCHAR(80) NOT NULL DEFAULT 'PUBLICO',
    timezone        VARCHAR(64) NOT NULL DEFAULT 'America/Bogota',
    status          VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS nx_user (
    id              VARCHAR(64) PRIMARY KEY,
    org_id          VARCHAR(64) NOT NULL REFERENCES nx_organization(id),
    email           VARCHAR(180) NOT NULL UNIQUE,
    full_name       VARCHAR(180) NOT NULL,
    role            VARCHAR(40) NOT NULL, -- ADMIN, ARCHITECT, STEWARD, OPERATOR, CONSUMER, AUDITOR
    password_hash   VARCHAR(255) NOT NULL,
    active          BOOLEAN NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS nx_license (
    id              VARCHAR(64) PRIMARY KEY,
    license_id      VARCHAR(80) NOT NULL,
    customer_name   VARCHAR(200) NOT NULL,
    customer_tax_id VARCHAR(80),
    tier            VARCHAR(40) NOT NULL,
    envelope_json   TEXT NOT NULL,
    payload_json    TEXT NOT NULL,
    activated_by    VARCHAR(180) NOT NULL,
    activated_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    active          BOOLEAN NOT NULL DEFAULT TRUE
);

CREATE TABLE IF NOT EXISTS nx_system_config (
    config_key      VARCHAR(120) PRIMARY KEY,
    config_value    TEXT NOT NULL,
    category        VARCHAR(60) NOT NULL, -- GOVERNANCE, AI, SECURITY, MAIL, LIMITS, GENERAL
    description     VARCHAR(300),
    updated_by      VARCHAR(180),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- M01 Universal Connector
CREATE TABLE IF NOT EXISTS nx_source (
    id              VARCHAR(64) PRIMARY KEY,
    org_id          VARCHAR(64) NOT NULL REFERENCES nx_organization(id),
    environment     VARCHAR(24) NOT NULL DEFAULT 'DEV', -- DEV, QA, PROD
    name            VARCHAR(160) NOT NULL,
    connector_type  VARCHAR(40) NOT NULL, -- POSTGRESQL, ORACLE, SQLSERVER, MYSQL, MARIADB, REST, SOAP, FILE, WEBHOOK
    owner_name      VARCHAR(160) NOT NULL,
    purpose         VARCHAR(400) NOT NULL,
    config_json     TEXT NOT NULL,
    health_status   VARCHAR(32) NOT NULL DEFAULT 'UNKNOWN',
    last_tested_at  TIMESTAMPTZ,
    last_error      TEXT,
    created_by      VARCHAR(180),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- M02 Smart Discovery
CREATE TABLE IF NOT EXISTS nx_schema_snapshot (
    id              VARCHAR(64) PRIMARY KEY,
    source_id       VARCHAR(64) NOT NULL REFERENCES nx_source(id) ON DELETE CASCADE,
    org_id          VARCHAR(64) NOT NULL,
    snapshot_hash   VARCHAR(128) NOT NULL,
    asset_count     INT NOT NULL DEFAULT 0,
    pii_count       INT NOT NULL DEFAULT 0,
    diff_summary    TEXT,
    created_by      VARCHAR(180),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS nx_asset (
    id              VARCHAR(64) PRIMARY KEY,
    snapshot_id     VARCHAR(64) NOT NULL REFERENCES nx_schema_snapshot(id) ON DELETE CASCADE,
    source_id       VARCHAR(64) NOT NULL REFERENCES nx_source(id) ON DELETE CASCADE,
    org_id          VARCHAR(64) NOT NULL,
    schema_name     VARCHAR(120),
    asset_name      VARCHAR(180) NOT NULL,
    asset_type      VARCHAR(40) NOT NULL, -- TABLE, VIEW, ENDPOINT, COLLECTION, FILE
    classification  VARCHAR(40) NOT NULL DEFAULT 'INTERNAL', -- PUBLIC, INTERNAL, CONFIDENTIAL, RESTRICTED
    row_estimate    BIGINT DEFAULT 0,
    columns_json    TEXT NOT NULL,
    relations_json  TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- M03 API Factory
CREATE TABLE IF NOT EXISTS nx_service_api (
    id              VARCHAR(64) PRIMARY KEY,
    org_id          VARCHAR(64) NOT NULL REFERENCES nx_organization(id),
    environment     VARCHAR(24) NOT NULL DEFAULT 'DEV',
    source_id       VARCHAR(64) NOT NULL REFERENCES nx_source(id),
    asset_id        VARCHAR(64),
    name            VARCHAR(160) NOT NULL,
    route_path      VARCHAR(200) NOT NULL,
    http_method     VARCHAR(16) NOT NULL DEFAULT 'GET',
    version         VARCHAR(32) NOT NULL DEFAULT '1.0.0',
    status          VARCHAR(32) NOT NULL DEFAULT 'DRAFT', -- DRAFT, PENDING_APPROVAL, PUBLISHED, SUSPENDED, DEPRECATED
    owner_name      VARCHAR(160) NOT NULL,
    purpose         VARCHAR(400) NOT NULL,
    classification  VARCHAR(40) NOT NULL DEFAULT 'INTERNAL',
    descriptor_json TEXT NOT NULL,
    openapi_json    TEXT NOT NULL,
    rate_limit_rpm  INT NOT NULL DEFAULT 120,
    timeout_ms      INT NOT NULL DEFAULT 5000,
    call_count      BIGINT NOT NULL DEFAULT 0,
    avg_latency_ms  DOUBLE PRECISION NOT NULL DEFAULT 0,
    approved_by     VARCHAR(180),
    approved_at     TIMESTAMPTZ,
    created_by      VARCHAR(180),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- M04 Semantic Intelligence
CREATE TABLE IF NOT EXISTS nx_canonical_concept (
    id              VARCHAR(64) PRIMARY KEY,
    org_id          VARCHAR(64) NOT NULL REFERENCES nx_organization(id),
    domain          VARCHAR(100) NOT NULL,
    name            VARCHAR(160) NOT NULL,
    description     VARCHAR(500),
    owner_name      VARCHAR(160),
    attributes_json TEXT NOT NULL,
    version         VARCHAR(32) NOT NULL DEFAULT '1.0.0',
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS nx_semantic_mapping (
    id              VARCHAR(64) PRIMARY KEY,
    org_id          VARCHAR(64) NOT NULL REFERENCES nx_organization(id),
    concept_id      VARCHAR(64) NOT NULL REFERENCES nx_canonical_concept(id) ON DELETE CASCADE,
    source_id       VARCHAR(64) NOT NULL REFERENCES nx_source(id) ON DELETE CASCADE,
    asset_name      VARCHAR(180) NOT NULL,
    mappings_json   TEXT NOT NULL,
    confidence      DOUBLE PRECISION NOT NULL DEFAULT 1.0,
    origin          VARCHAR(32) NOT NULL DEFAULT 'HUMAN', -- HUMAN, SYMBOLIC_EXPERT, LLM_EXPERT
    status          VARCHAR(32) NOT NULL DEFAULT 'PROPOSED', -- PROPOSED, APPROVED, REJECTED
    approved_by     VARCHAR(180),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- M05 Integration Studio & M07 Transformation
CREATE TABLE IF NOT EXISTS nx_flow (
    id              VARCHAR(64) PRIMARY KEY,
    org_id          VARCHAR(64) NOT NULL REFERENCES nx_organization(id),
    environment     VARCHAR(24) NOT NULL DEFAULT 'DEV',
    name            VARCHAR(180) NOT NULL,
    description     VARCHAR(500),
    version         VARCHAR(32) NOT NULL DEFAULT '1.0.0',
    status          VARCHAR(32) NOT NULL DEFAULT 'DRAFT', -- DRAFT, PUBLISHED, SUSPENDED
    graph_json      TEXT NOT NULL,
    quality_rules   TEXT,
    created_by      VARCHAR(180),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS nx_flow_run (
    id              VARCHAR(64) PRIMARY KEY,
    flow_id         VARCHAR(64) NOT NULL REFERENCES nx_flow(id) ON DELETE CASCADE,
    org_id          VARCHAR(64) NOT NULL,
    mode            VARCHAR(24) NOT NULL DEFAULT 'SIMULATION', -- SIMULATION, LIVE
    status          VARCHAR(32) NOT NULL, -- COMPLETED, FAILED, PARTIAL
    records_in      INT NOT NULL DEFAULT 0,
    records_out     INT NOT NULL DEFAULT 0,
    records_quarantined INT NOT NULL DEFAULT 0,
    duration_ms     BIGINT NOT NULL DEFAULT 0,
    trace_json      TEXT,
    triggered_by    VARCHAR(180),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS nx_quarantine_record (
    id              VARCHAR(64) PRIMARY KEY,
    flow_run_id     VARCHAR(64) REFERENCES nx_flow_run(id) ON DELETE SET NULL,
    org_id          VARCHAR(64) NOT NULL,
    source_name     VARCHAR(160),
    error_code      VARCHAR(60) NOT NULL,
    error_message   VARCHAR(400) NOT NULL,
    payload_masked  TEXT NOT NULL,
    status          VARCHAR(32) NOT NULL DEFAULT 'OPEN', -- OPEN, RESOLVED, DISCARDED
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- M06 Event Hub
CREATE TABLE IF NOT EXISTS nx_event_channel (
    id              VARCHAR(64) PRIMARY KEY,
    org_id          VARCHAR(64) NOT NULL REFERENCES nx_organization(id),
    name            VARCHAR(160) NOT NULL,
    channel_type    VARCHAR(32) NOT NULL DEFAULT 'WEBHOOK', -- WEBHOOK, CDC, POLLING, TOPIC
    source_id       VARCHAR(64),
    schema_version  VARCHAR(32) NOT NULL DEFAULT '1.0.0',
    status          VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    events_total    BIGINT NOT NULL DEFAULT 0,
    dlq_count       BIGINT NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS nx_event_log (
    id              VARCHAR(64) PRIMARY KEY,
    channel_id      VARCHAR(64) NOT NULL REFERENCES nx_event_channel(id) ON DELETE CASCADE,
    org_id          VARCHAR(64) NOT NULL,
    event_type      VARCHAR(120) NOT NULL,
    correlation_id  VARCHAR(80),
    status          VARCHAR(32) NOT NULL DEFAULT 'DELIVERED', -- DELIVERED, RETRIED, DLQ, REPLAYED
    payload_json    TEXT NOT NULL,
    error_message   TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- M08 Process Orchestrator
CREATE TABLE IF NOT EXISTS nx_process_definition (
    id              VARCHAR(64) PRIMARY KEY,
    org_id          VARCHAR(64) NOT NULL REFERENCES nx_organization(id),
    name            VARCHAR(180) NOT NULL,
    trigger_type    VARCHAR(40) NOT NULL, -- EVENT, API, SCHEDULE, MANUAL
    steps_json      TEXT NOT NULL,
    sla_hours       INT NOT NULL DEFAULT 24,
    status          VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS nx_human_task (
    id              VARCHAR(64) PRIMARY KEY,
    process_id      VARCHAR(64) REFERENCES nx_process_definition(id) ON DELETE SET NULL,
    org_id          VARCHAR(64) NOT NULL,
    title           VARCHAR(200) NOT NULL,
    description     TEXT,
    assigned_role   VARCHAR(40) NOT NULL,
    status          VARCHAR(32) NOT NULL DEFAULT 'PENDING', -- PENDING, APPROVED, REJECTED, ESCALATED
    due_at          TIMESTAMPTZ,
    decision_by     VARCHAR(180),
    decision_note   TEXT,
    context_json    TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- M09 Analytics & M10 Portal Consumers
CREATE TABLE IF NOT EXISTS nx_consumer_app (
    id              VARCHAR(64) PRIMARY KEY,
    org_id          VARCHAR(64) NOT NULL REFERENCES nx_organization(id),
    name            VARCHAR(160) NOT NULL,
    contact_email   VARCHAR(180) NOT NULL,
    purpose         VARCHAR(400) NOT NULL,
    api_key_hash    VARCHAR(128) NOT NULL,
    api_key_prefix  VARCHAR(24) NOT NULL,
    status          VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- M12 Immutable Audit Trail (insert-only by convention)
CREATE TABLE IF NOT EXISTS nx_audit_log (
    id              BIGSERIAL PRIMARY KEY,
    org_id          VARCHAR(64),
    actor           VARCHAR(180) NOT NULL,
    action          VARCHAR(80) NOT NULL,
    entity_type     VARCHAR(60) NOT NULL,
    entity_id       VARCHAR(80),
    reason          VARCHAR(400),
    before_json     TEXT,
    after_json      TEXT,
    correlation_id  VARCHAR(80),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_audit_created ON nx_audit_log(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_audit_entity ON nx_audit_log(entity_type, entity_id);
CREATE INDEX IF NOT EXISTS idx_source_org ON nx_source(org_id);
CREATE INDEX IF NOT EXISTS idx_api_org_route ON nx_service_api(org_id, route_path);

-- Seed default organization, configs, and demo data (idempotent)
INSERT INTO nx_organization (id, slug, name, sector, timezone)
VALUES ('org-default', 'principal', 'Organizacion Principal', 'PUBLICO', 'America/Bogota')
ON CONFLICT (id) DO NOTHING;

INSERT INTO nx_system_config (config_key, config_value, category, description) VALUES
('governance.dev.require_approval', 'false', 'GOVERNANCE', 'Permitir publicacion en 1 clic en ambiente DEV/SANDBOX'),
('governance.qa.require_approval', 'true', 'GOVERNANCE', 'Exigir aprobacion de dueno/arquitecto en ambiente QA'),
('governance.prod.require_approval', 'true', 'GOVERNANCE', 'Exigir aprobacion segregada en ambiente PROD'),
('ai.engine.url', 'http://nexus-ai:8090', 'AI', 'URL del motor experto neuro-simbolico nexus-ai'),
('ai.llm.enabled', 'false', 'AI', 'Habilitar capa neuronal LLM adicional al motor simbolico offline'),
('ai.llm.provider', 'OLLAMA_LOCAL', 'AI', 'Proveedor LLM: OLLAMA_LOCAL, ANTHROPIC, OPENAI, AZURE_OPENAI'),
('ai.llm.endpoint', 'http://localhost:11434', 'AI', 'Endpoint del modelo LLM configurado'),
('ai.llm.model', 'llama3.1:8b', 'AI', 'Nombre del modelo LLM autorizado'),
('ai.anonymize_pii', 'true', 'AI', 'Anonimizar datos sensibles antes de cualquier llamada LLM externa'),
('gateway.default_rate_limit_rpm', '120', 'LIMITS', 'Cuota por defecto de peticiones por minuto por API'),
('gateway.default_timeout_ms', '5000', 'LIMITS', 'Timeout por defecto en milisegundos para consultas a fuentes'),
('gateway.max_page_size', '200', 'LIMITS', 'Maximo numero de registros por pagina en respuestas de API'),
('platform.app_name', 'NEXUS INTELLIGENCE', 'GENERAL', 'Nombre visible de la plataforma'),
('platform.version', '3.0.0', 'GENERAL', 'Version desplegada de la plataforma'),
('mail.smtp.host', '', 'MAIL', 'Servidor SMTP corporativo para notificaciones y alertas'),
('mail.smtp.port', '587', 'MAIL', 'Puerto SMTP')
ON CONFLICT (config_key) DO NOTHING;
