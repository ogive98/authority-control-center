-- V2 — verticale pilote : clients, tenants, instances, installations, jetons d'enrôlement,
-- licences signées Ed25519, opérations administratives, clés de signature.

CREATE TABLE cc_signing_key (
    key_id             TEXT        PRIMARY KEY,
    algorithm          TEXT        NOT NULL CHECK (algorithm IN ('ed25519')),
    public_key         TEXT        NOT NULL,
    private_key_pkcs8  TEXT        NOT NULL,
    status             TEXT        NOT NULL CHECK (status IN ('ACTIVE', 'RETIRED')),
    created_at         TIMESTAMPTZ NOT NULL
);

CREATE TABLE cc_platform_customer (
    id             UUID        PRIMARY KEY,
    name           TEXT        NOT NULL,
    contact_email  TEXT,
    status         TEXT        NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'DISABLED')),
    created_at     TIMESTAMPTZ NOT NULL
);

CREATE TABLE cc_tenant_reference (
    id          UUID        PRIMARY KEY,
    customer_id UUID        NOT NULL REFERENCES cc_platform_customer (id),
    name        TEXT        NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL
);

CREATE TABLE cc_managed_instance (
    id          UUID        PRIMARY KEY,
    customer_id UUID        NOT NULL REFERENCES cc_platform_customer (id),
    tenant_id   UUID        REFERENCES cc_tenant_reference (id),
    name        TEXT        NOT NULL,
    environment TEXT        NOT NULL DEFAULT 'production',
    status      TEXT        NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'ACTIVE', 'REVOKED', 'DISABLED')),
    created_at  TIMESTAMPTZ NOT NULL,
    updated_at  TIMESTAMPTZ NOT NULL
);

CREATE TABLE cc_enrollment_token (
    id          UUID        PRIMARY KEY,
    instance_id UUID        NOT NULL REFERENCES cc_managed_instance (id),
    token_hash  TEXT        NOT NULL UNIQUE,
    status      TEXT        NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'USED', 'EXPIRED', 'REVOKED')),
    expires_at  TIMESTAMPTZ NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL,
    used_at     TIMESTAMPTZ,
    revoked_at  TIMESTAMPTZ
);

CREATE INDEX cc_enrollment_token_instance_idx ON cc_enrollment_token (instance_id, created_at DESC);

CREATE TABLE cc_installation (
    id                  UUID        PRIMARY KEY,
    instance_id         UUID        NOT NULL REFERENCES cc_managed_instance (id),
    machine_fingerprint TEXT        NOT NULL,
    public_key          TEXT        NOT NULL,
    app_version         TEXT        NOT NULL,
    platform            TEXT        NOT NULL,
    hostname            TEXT,
    status              TEXT        NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'REVOKED')),
    enrolled_at         TIMESTAMPTZ NOT NULL,
    last_seen_at        TIMESTAMPTZ,
    last_health         TEXT,
    last_clock_skew_ms  BIGINT,
    revoked_at          TIMESTAMPTZ,
    revoked_reason      TEXT
);

CREATE INDEX cc_installation_instance_idx ON cc_installation (instance_id);

CREATE TABLE cc_license (
    id               UUID        PRIMARY KEY,
    customer_id      UUID        NOT NULL REFERENCES cc_platform_customer (id),
    instance_id      UUID        NOT NULL REFERENCES cc_managed_instance (id),
    plan             TEXT        NOT NULL,
    status           TEXT        NOT NULL DEFAULT 'ISSUED' CHECK (status IN ('ISSUED', 'REVOKED')),
    issued_at        TIMESTAMPTZ NOT NULL,
    expires_at       TIMESTAMPTZ NOT NULL,
    grace_days       INTEGER     NOT NULL CHECK (grace_days >= 0 AND grace_days <= 365),
    license_version  INTEGER     NOT NULL,
    key_id           TEXT        NOT NULL REFERENCES cc_signing_key (key_id),
    document         JSONB       NOT NULL,
    document_hash    TEXT        NOT NULL,
    created_by       UUID        NOT NULL,
    revoked_at       TIMESTAMPTZ,
    revoked_reason   TEXT
);

CREATE INDEX cc_license_instance_idx ON cc_license (instance_id, issued_at DESC);

CREATE TABLE cc_license_event (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    license_id  UUID        NOT NULL REFERENCES cc_license (id),
    event_type  TEXT        NOT NULL,
    actor_id    TEXT,
    occurred_at TIMESTAMPTZ NOT NULL,
    metadata    JSONB       NOT NULL DEFAULT '{}'::jsonb
);

CREATE TABLE cc_operation (
    id                 UUID        PRIMARY KEY,
    operation_type     TEXT        NOT NULL,
    target_type        TEXT        NOT NULL,
    target_id          TEXT,
    requested_by       UUID        NOT NULL,
    requested_at       TIMESTAMPTZ NOT NULL,
    reason             TEXT,
    risk_level         TEXT        NOT NULL CHECK (risk_level IN ('L0', 'L1', 'L2', 'L3')),
    approval_state     TEXT        NOT NULL CHECK (approval_state IN ('NOT_REQUIRED', 'PENDING_APPROVAL', 'APPROVED', 'REJECTED')),
    execution_state    TEXT        NOT NULL CHECK (execution_state IN ('DRAFT', 'PENDING_APPROVAL', 'APPROVED', 'DISPATCHED', 'ACKNOWLEDGED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'EXPIRED', 'CANCELLED')),
    idempotency_key    TEXT,
    correlation_id     TEXT,
    result_reference   TEXT,
    completed_at       TIMESTAMPTZ
);

CREATE UNIQUE INDEX cc_operation_idempotency_idx ON cc_operation (idempotency_key) WHERE idempotency_key IS NOT NULL;
