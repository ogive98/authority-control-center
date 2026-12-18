-- V5 — L6 : télémétrie passive (L6.1) et commandes allowlistées signées (L6.2).
-- La télémétrie est un dernier instantané par installation (rétention courte, écrasé à chaque envoi).
-- Les commandes sont des documents signés Ed25519 à usage unique (nonce, expiration, idempotence).

CREATE TABLE cc_installation_telemetry (
    installation_id UUID        PRIMARY KEY REFERENCES cc_installation (id),
    instance_id     UUID        NOT NULL REFERENCES cc_managed_instance (id),
    app_version     TEXT        NOT NULL,
    health          TEXT        NOT NULL CHECK (health IN ('OK', 'DEGRADED', 'FAILING')),
    components      JSONB       NOT NULL DEFAULT '[]'::jsonb,
    metrics         JSONB       NOT NULL DEFAULT '{}'::jsonb,
    collected_at    TIMESTAMPTZ NOT NULL,
    received_at     TIMESTAMPTZ NOT NULL,
    clock_skew_ms   BIGINT
);

CREATE INDEX cc_installation_telemetry_instance_idx ON cc_installation_telemetry (instance_id);

CREATE TABLE cc_command (
    id              UUID        PRIMARY KEY,
    operation_id    UUID        NOT NULL REFERENCES cc_operation (id),
    installation_id UUID        NOT NULL REFERENCES cc_installation (id),
    instance_id     UUID        NOT NULL REFERENCES cc_managed_instance (id),
    command_type    TEXT        NOT NULL,
    schema_version  INTEGER     NOT NULL DEFAULT 1 CHECK (schema_version = 1),
    issued_at       TIMESTAMPTZ NOT NULL,
    expires_at      TIMESTAMPTZ NOT NULL,
    nonce           TEXT        NOT NULL UNIQUE,
    idempotency_key TEXT        NOT NULL UNIQUE,
    parameters      JSONB       NOT NULL DEFAULT '{}'::jsonb,
    policy_context  JSONB       NOT NULL DEFAULT '{}'::jsonb,
    key_id          TEXT        NOT NULL REFERENCES cc_signing_key (key_id),
    document        JSONB       NOT NULL,
    document_hash   TEXT        NOT NULL,
    status          TEXT        NOT NULL DEFAULT 'ISSUED'
                    CHECK (status IN ('ISSUED', 'DELIVERED', 'SUCCEEDED', 'FAILED', 'EXPIRED', 'CANCELLED')),
    delivered_at    TIMESTAMPTZ,
    completed_at    TIMESTAMPTZ,
    result          JSONB,
    created_by      UUID        NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL
);

CREATE INDEX cc_command_instance_idx ON cc_command (instance_id, issued_at DESC);
CREATE INDEX cc_command_installation_idx ON cc_command (installation_id, status);
CREATE INDEX cc_command_list_idx ON cc_command (issued_at DESC, id DESC);
CREATE INDEX cc_command_expiry_idx ON cc_command (expires_at) WHERE status IN ('ISSUED', 'DELIVERED');

CREATE TABLE cc_command_event (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    command_id  UUID        NOT NULL REFERENCES cc_command (id),
    event_type  TEXT        NOT NULL,
    actor_id    TEXT,
    occurred_at TIMESTAMPTZ NOT NULL,
    metadata    JSONB       NOT NULL DEFAULT '{}'::jsonb
);

CREATE INDEX cc_command_event_command_idx ON cc_command_event (command_id, occurred_at, id);
