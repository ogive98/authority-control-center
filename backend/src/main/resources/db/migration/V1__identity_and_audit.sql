-- V1 — identité opérateur, sessions, clés de secours, tentatives de connexion, audit chaîné.
-- Base dédiée authority_cc (ADR-0005) : aucune table legacy AUTHORITY n'est reprise.

CREATE TABLE cc_operator (
    id              UUID        PRIMARY KEY,
    email           TEXT        NOT NULL UNIQUE,
    display_name    TEXT        NOT NULL,
    password_hash   TEXT        NOT NULL,
    totp_secret_enc TEXT        NOT NULL,
    roles           TEXT[]      NOT NULL DEFAULT '{OPERATOR}',
    status          TEXT        NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'DISABLED')),
    created_at      TIMESTAMPTZ NOT NULL,
    updated_at      TIMESTAMPTZ NOT NULL
);

CREATE TABLE cc_operator_session (
    id          UUID        PRIMARY KEY,
    operator_id UUID        NOT NULL REFERENCES cc_operator (id) ON DELETE CASCADE,
    token_hash  TEXT        NOT NULL UNIQUE,
    csrf_hash   TEXT        NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL,
    expires_at  TIMESTAMPTZ NOT NULL,
    revoked_at  TIMESTAMPTZ,
    ip_address  TEXT,
    user_agent  TEXT
);

CREATE INDEX cc_operator_session_operator_idx ON cc_operator_session (operator_id);

CREATE TABLE cc_operator_recovery_code (
    id          UUID        PRIMARY KEY,
    operator_id UUID        NOT NULL REFERENCES cc_operator (id) ON DELETE CASCADE,
    batch_id    UUID        NOT NULL,
    position    INTEGER     NOT NULL,
    code_hash   TEXT        NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL,
    used_at     TIMESTAMPTZ,
    UNIQUE (operator_id, batch_id, position)
);

CREATE TABLE cc_operator_login_attempt (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    operator_id  UUID,
    email        TEXT        NOT NULL,
    kind         TEXT        NOT NULL CHECK (kind IN ('PASSWORD', 'MFA', 'RECOVERY')),
    success      BOOLEAN     NOT NULL,
    ip_address   TEXT,
    attempted_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX cc_operator_login_attempt_lookup_idx
    ON cc_operator_login_attempt (email, kind, attempted_at DESC);

CREATE TABLE cc_audit_event (
    sequence       BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    id             UUID        NOT NULL UNIQUE,
    occurred_at    TIMESTAMPTZ NOT NULL,
    actor_type     TEXT        NOT NULL,
    actor_id       TEXT,
    action         TEXT        NOT NULL,
    target_type    TEXT,
    target_id      TEXT,
    metadata       JSONB       NOT NULL DEFAULT '{}'::jsonb,
    correlation_id TEXT,
    prev_hash      TEXT        NOT NULL,
    hash           TEXT        NOT NULL
);

CREATE INDEX cc_audit_event_occurred_at_idx ON cc_audit_event (occurred_at DESC);
