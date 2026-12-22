-- V11 — L9.3 : Support & Customer Success (CC-ADR-019) — tickets, SLA, consentements de diagnostic,
-- interventions et base de connaissance. Aucun accès aux données métier ERP : le diagnostic lit
-- uniquement la télémétrie et le registre déjà reçus par le Control Center, sous consentement actif.

CREATE TABLE cc_support_ticket (
    id                     UUID        PRIMARY KEY,
    number                 TEXT        NOT NULL UNIQUE CHECK (number ~ '^SUP-[0-9]{4}-[0-9]{6}$'),
    customer_id            UUID        NOT NULL REFERENCES cc_platform_customer (id),
    instance_id            UUID        REFERENCES cc_managed_instance (id),
    subject                TEXT        NOT NULL,
    description            TEXT        NOT NULL,
    category               TEXT        NOT NULL CHECK (category IN ('INCIDENT', 'REQUEST', 'QUESTION', 'CHANGE')),
    priority               TEXT        NOT NULL CHECK (priority IN ('P1', 'P2', 'P3', 'P4')),
    status                 TEXT        NOT NULL DEFAULT 'OPEN'
        CHECK (status IN ('OPEN', 'IN_PROGRESS', 'WAITING_CUSTOMER', 'RESOLVED', 'CLOSED')),
    assigned_to            UUID        REFERENCES cc_operator (id),
    sla_response_due_at    TIMESTAMPTZ NOT NULL,
    sla_resolution_due_at  TIMESTAMPTZ NOT NULL,
    first_response_at      TIMESTAMPTZ,
    resolved_at            TIMESTAMPTZ,
    closed_at              TIMESTAMPTZ,
    resolution_summary     TEXT,
    satisfaction_score     INTEGER     CHECK (satisfaction_score IS NULL OR satisfaction_score BETWEEN 1 AND 5),
    satisfaction_comment   TEXT,
    satisfaction_at        TIMESTAMPTZ,
    created_at             TIMESTAMPTZ NOT NULL,
    created_by             UUID        NOT NULL,
    updated_at             TIMESTAMPTZ NOT NULL
);

CREATE INDEX cc_support_ticket_list_idx ON cc_support_ticket (created_at DESC, id DESC);
CREATE INDEX cc_support_ticket_customer_idx ON cc_support_ticket (customer_id, created_at DESC, id DESC);
CREATE INDEX cc_support_ticket_status_idx ON cc_support_ticket (status, priority);
CREATE INDEX cc_support_ticket_assignee_idx ON cc_support_ticket (assigned_to);

CREATE TABLE cc_support_ticket_event (
    id          UUID        PRIMARY KEY,
    ticket_id   UUID        NOT NULL REFERENCES cc_support_ticket (id),
    event_type  TEXT        NOT NULL CHECK (event_type IN (
                    'CREATED', 'ASSIGNED', 'COMMENT', 'FIRST_RESPONSE', 'STATUS_CHANGED', 'PRIORITY_CHANGED',
                    'SATISFACTION_RECORDED', 'DIAGNOSTIC_CONSENT_GRANTED', 'DIAGNOSTIC_CONSENT_REVOKED',
                    'INTERVENTION_CREATED', 'INTERVENTION_COMPLETED', 'INTERVENTION_CANCELLED')),
    actor_type  TEXT        NOT NULL CHECK (actor_type IN ('OPERATOR', 'SYSTEM')),
    actor_id    UUID,
    body        TEXT,
    metadata    JSONB       NOT NULL DEFAULT '{}'::jsonb,
    occurred_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX cc_support_ticket_event_idx ON cc_support_ticket_event (ticket_id, occurred_at ASC, id ASC);

CREATE TABLE cc_support_diagnostic_consent (
    id             UUID        PRIMARY KEY,
    ticket_id      UUID        NOT NULL REFERENCES cc_support_ticket (id),
    customer_id    UUID        NOT NULL REFERENCES cc_platform_customer (id),
    instance_id    UUID        NOT NULL REFERENCES cc_managed_instance (id),
    scope          TEXT        NOT NULL CHECK (scope IN ('TELEMETRY', 'REGISTRY', 'ALL')),
    reason         TEXT        NOT NULL,
    valid_from     TIMESTAMPTZ NOT NULL,
    valid_until    TIMESTAMPTZ NOT NULL,
    status         TEXT        NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'REVOKED')),
    granted_at     TIMESTAMPTZ NOT NULL,
    granted_by     UUID        NOT NULL,
    revoked_at     TIMESTAMPTZ,
    revoked_reason TEXT,
    CHECK (valid_until > valid_from),
    CHECK (valid_until <= valid_from + INTERVAL '7 days')
);

CREATE INDEX cc_support_diagnostic_consent_ticket_idx ON cc_support_diagnostic_consent (ticket_id, granted_at DESC, id DESC);
CREATE INDEX cc_support_diagnostic_consent_instance_idx ON cc_support_diagnostic_consent (instance_id, status);

CREATE TABLE cc_support_intervention (
    id               UUID        PRIMARY KEY,
    ticket_id        UUID        NOT NULL REFERENCES cc_support_ticket (id),
    instance_id      UUID        REFERENCES cc_managed_instance (id),
    kind             TEXT        NOT NULL CHECK (kind IN ('REMOTE_SESSION', 'ON_SITE', 'GUIDANCE', 'CONFIGURATION')),
    summary          TEXT        NOT NULL,
    report           TEXT,
    status           TEXT        NOT NULL DEFAULT 'PLANNED' CHECK (status IN ('PLANNED', 'COMPLETED', 'CANCELLED')),
    started_at       TIMESTAMPTZ NOT NULL,
    ended_at         TIMESTAMPTZ,
    created_at       TIMESTAMPTZ NOT NULL,
    created_by       UUID        NOT NULL,
    completed_at     TIMESTAMPTZ,
    completed_by     UUID,
    cancelled_at     TIMESTAMPTZ,
    cancelled_reason TEXT,
    CHECK (status <> 'COMPLETED' OR (report IS NOT NULL AND ended_at IS NOT NULL))
);

CREATE INDEX cc_support_intervention_ticket_idx ON cc_support_intervention (ticket_id, created_at DESC, id DESC);
CREATE INDEX cc_support_intervention_list_idx ON cc_support_intervention (created_at DESC, id DESC);

CREATE TABLE cc_support_article (
    id               UUID        PRIMARY KEY,
    slug             TEXT        NOT NULL UNIQUE CHECK (slug ~ '^[a-z][a-z0-9-]{1,59}$'),
    title            TEXT        NOT NULL,
    body             TEXT        NOT NULL,
    audience         TEXT        NOT NULL CHECK (audience IN ('INTERNAL', 'CUSTOMER')),
    status           TEXT        NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'PUBLISHED', 'WITHDRAWN')),
    created_at       TIMESTAMPTZ NOT NULL,
    created_by       UUID        NOT NULL,
    published_at     TIMESTAMPTZ,
    withdrawn_at     TIMESTAMPTZ,
    withdrawn_reason TEXT
);

CREATE INDEX cc_support_article_list_idx ON cc_support_article (created_at DESC, id DESC);
CREATE INDEX cc_support_article_audience_idx ON cc_support_article (audience, status);
