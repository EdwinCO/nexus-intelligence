-- NEXUS INTELLIGENCE — V2 Delivery Receipts & Idempotency (RT-05, RT-06, RT-11, RT-12)
-- Developer: Xentury Solutions <info@xenturysolutions.com>

CREATE TABLE IF NOT EXISTS nx_delivery_receipt (
    id VARCHAR(64) PRIMARY KEY,
    org_id VARCHAR(64) NOT NULL,
    api_id VARCHAR(64) NOT NULL REFERENCES nx_service_api(id) ON DELETE CASCADE,
    idempotency_key VARCHAR(255) NOT NULL,
    correlation_id VARCHAR(128) NOT NULL,
    entity_reference VARCHAR(255),
    instrument_reference VARCHAR(255),
    status VARCHAR(32) NOT NULL,
    attempt_count INT NOT NULL DEFAULT 1,
    payload_sha256 VARCHAR(64) NOT NULL,
    receipt_sha256 VARCHAR(64) NOT NULL,
    external_reference VARCHAR(255),
    event_stage VARCHAR(64) NOT NULL DEFAULT 'APOYO_TECNICO_ENTREGADO',
    error_message TEXT,
    response_json TEXT,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    confirmed_at TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (api_id, idempotency_key)
);

CREATE INDEX IF NOT EXISTS idx_nx_delivery_api_status ON nx_delivery_receipt(api_id, status);
CREATE INDEX IF NOT EXISTS idx_nx_delivery_entity_ref ON nx_delivery_receipt(entity_reference);
