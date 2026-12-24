-- V16 — L15 : observabilité avancée (livraisons d'alertes) et console de support distante
-- par abonnement sous consentement audité (CC-ADR-025). Aucune donnée métier ERP, aucun shell distant :
-- la console ne lit que les données déjà reçues et ne demande que des commandes allowlistées signées.

CREATE TABLE cc_alert_delivery (
    id          UUID        PRIMARY KEY,
    channel     TEXT        NOT NULL CHECK (channel IN ('WEBHOOK')),
    alert_code  TEXT        NOT NULL,
    severity    TEXT        NOT NULL CHECK (severity IN ('INFO', 'WARN', 'CRITICAL')),
    dedupe_key  TEXT        NOT NULL,
    attempt     INTEGER     NOT NULL CHECK (attempt >= 1),
    status      TEXT        NOT NULL CHECK (status IN ('SENT', 'FAILED')),
    http_status INTEGER,
    error       TEXT,
    duration_ms INTEGER     NOT NULL CHECK (duration_ms >= 0),
    created_at  TIMESTAMPTZ NOT NULL
);

CREATE INDEX cc_alert_delivery_key_idx ON cc_alert_delivery (dedupe_key, channel, created_at DESC);
CREATE INDEX cc_alert_delivery_list_idx ON cc_alert_delivery (created_at DESC, id DESC);

CREATE TABLE cc_support_remote_session (
    id              UUID        PRIMARY KEY,
    ticket_id       UUID        NOT NULL REFERENCES cc_support_ticket (id),
    customer_id     UUID        NOT NULL REFERENCES cc_platform_customer (id),
    instance_id     UUID        NOT NULL REFERENCES cc_managed_instance (id),
    subscription_id UUID        NOT NULL REFERENCES cc_billing_subscription (id),
    consent_id      UUID        NOT NULL REFERENCES cc_support_diagnostic_consent (id),
    status          TEXT        NOT NULL DEFAULT 'ACTIVE'
        CHECK (status IN ('ACTIVE', 'ENDED', 'REVOKED', 'EXPIRED')),
    reason          TEXT        NOT NULL,
    opened_at       TIMESTAMPTZ NOT NULL,
    opened_by       UUID        NOT NULL,
    expires_at      TIMESTAMPTZ NOT NULL,
    ended_at        TIMESTAMPTZ,
    ended_by        UUID,
    ended_reason    TEXT,
    CHECK (expires_at > opened_at)
);

CREATE INDEX cc_support_remote_session_ticket_idx
    ON cc_support_remote_session (ticket_id, opened_at DESC, id DESC);
CREATE INDEX cc_support_remote_session_instance_idx
    ON cc_support_remote_session (instance_id, status);

CREATE TABLE cc_support_remote_action (
    id              UUID        PRIMARY KEY,
    session_id      UUID        NOT NULL REFERENCES cc_support_remote_session (id),
    action_type     TEXT        NOT NULL CHECK (action_type IN (
                        'VIEW_TELEMETRY', 'VIEW_REGISTRY', 'VIEW_COMMANDS', 'VIEW_LICENSE', 'REQUEST_COMMAND')),
    parameters      JSONB       NOT NULL DEFAULT '{}'::jsonb,
    command_id      UUID        REFERENCES cc_command (id),
    outcome         TEXT        NOT NULL CHECK (outcome IN ('ALLOWED', 'DENIED')),
    denial_code     TEXT,
    actor_id        UUID        NOT NULL,
    idempotency_key TEXT,
    occurred_at     TIMESTAMPTZ NOT NULL
);

CREATE UNIQUE INDEX cc_support_remote_action_idem_idx
    ON cc_support_remote_action (idempotency_key) WHERE idempotency_key IS NOT NULL;
CREATE INDEX cc_support_remote_action_session_idx
    ON cc_support_remote_action (session_id, occurred_at, id);

ALTER TABLE cc_support_ticket_event DROP CONSTRAINT IF EXISTS cc_support_ticket_event_event_type_check;
ALTER TABLE cc_support_ticket_event ADD CONSTRAINT cc_support_ticket_event_event_type_check CHECK (event_type IN (
    'CREATED', 'ASSIGNED', 'COMMENT', 'FIRST_RESPONSE', 'STATUS_CHANGED', 'PRIORITY_CHANGED',
    'SATISFACTION_RECORDED', 'DIAGNOSTIC_CONSENT_GRANTED', 'DIAGNOSTIC_CONSENT_REVOKED',
    'INTERVENTION_CREATED', 'INTERVENTION_COMPLETED', 'INTERVENTION_CANCELLED',
    'REMOTE_SESSION_OPENED', 'REMOTE_SESSION_ENDED', 'REMOTE_SESSION_REVOKED',
    'REMOTE_SESSION_EXPIRED', 'REMOTE_COMMAND_REQUESTED'));
