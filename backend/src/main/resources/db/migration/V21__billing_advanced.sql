-- V21 — L27 : facturation avancée (CC-ADR-037) — avoirs, relances, version CGV, multi-devise.
-- Migration additive : tables d'avoirs et de relances, colonne de version CGV sur les factures.

ALTER TABLE cc_billing_invoice ADD COLUMN cgv_version TEXT;

CREATE TABLE cc_billing_credit_note (
    id             UUID        PRIMARY KEY,
    number         TEXT        NOT NULL UNIQUE,
    invoice_id     UUID        NOT NULL REFERENCES cc_billing_invoice (id),
    customer_id    UUID        NOT NULL REFERENCES cc_platform_customer (id),
    edition_code   TEXT        REFERENCES cc_edition (code),
    currency       CHAR(3)     NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    subtotal_minor BIGINT      NOT NULL CHECK (subtotal_minor > 0),
    tax_rate_bp    INTEGER     NOT NULL CHECK (tax_rate_bp BETWEEN 0 AND 3000),
    tax_minor      BIGINT      NOT NULL CHECK (tax_minor >= 0),
    total_minor    BIGINT      NOT NULL CHECK (total_minor > 0),
    reason         TEXT        NOT NULL,
    issued_at      TIMESTAMPTZ NOT NULL,
    issued_by      UUID        NOT NULL,
    CHECK (total_minor = subtotal_minor + tax_minor)
);

CREATE INDEX cc_billing_credit_note_invoice_idx ON cc_billing_credit_note (invoice_id, issued_at);
CREATE INDEX cc_billing_credit_note_list_idx ON cc_billing_credit_note (issued_at DESC, id DESC);
CREATE INDEX cc_billing_credit_note_customer_idx ON cc_billing_credit_note (customer_id);
CREATE INDEX cc_billing_credit_note_edition_idx ON cc_billing_credit_note (edition_code);

CREATE TABLE cc_billing_reminder (
    id           UUID        PRIMARY KEY,
    invoice_id   UUID        NOT NULL REFERENCES cc_billing_invoice (id),
    level        INTEGER     NOT NULL CHECK (level BETWEEN 1 AND 3),
    trigger_type TEXT        NOT NULL CHECK (trigger_type IN ('AUTOMATIC', 'MANUAL')),
    reason       TEXT        NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL,
    created_by   UUID,
    UNIQUE (invoice_id, level)
);

CREATE INDEX cc_billing_reminder_invoice_idx ON cc_billing_reminder (invoice_id, level);
CREATE INDEX cc_billing_reminder_list_idx ON cc_billing_reminder (created_at DESC, id DESC);
