-- V7 — L9.1 : facturation (DEC-014) — domaine commercial autonome, séparé du métier ERP.
-- Aucune donnée comptable client, aucun secret ni connecteur de paiement réel : encaissements saisis manuellement.

CREATE TABLE cc_billing_plan (
    id                UUID        PRIMARY KEY,
    code              TEXT        NOT NULL UNIQUE,
    name              TEXT        NOT NULL,
    edition_code      TEXT        REFERENCES cc_edition (code),
    currency          CHAR(3)     NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    interval          TEXT        NOT NULL CHECK (interval IN ('MONTHLY', 'YEARLY')),
    unit_amount_minor BIGINT      NOT NULL CHECK (unit_amount_minor >= 0),
    tax_rate_bp       INTEGER     NOT NULL DEFAULT 0 CHECK (tax_rate_bp BETWEEN 0 AND 3000),
    status            TEXT        NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'RETIRED')),
    created_at        TIMESTAMPTZ NOT NULL,
    created_by        UUID        NOT NULL,
    retired_at        TIMESTAMPTZ,
    retired_reason    TEXT
);

CREATE INDEX cc_billing_plan_list_idx ON cc_billing_plan (created_at DESC, id DESC);

CREATE TABLE cc_billing_subscription (
    id           UUID        PRIMARY KEY,
    customer_id  UUID        NOT NULL REFERENCES cc_platform_customer (id),
    plan_id      UUID        NOT NULL REFERENCES cc_billing_plan (id),
    edition_code TEXT        REFERENCES cc_edition (code),
    quantity     INTEGER     NOT NULL CHECK (quantity BETWEEN 1 AND 1000),
    status       TEXT        NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'ENDED')),
    starts_on    DATE        NOT NULL,
    ends_on      DATE,
    created_at   TIMESTAMPTZ NOT NULL,
    created_by   UUID        NOT NULL,
    ended_at     TIMESTAMPTZ,
    ended_reason TEXT
);

CREATE INDEX cc_billing_subscription_list_idx ON cc_billing_subscription (created_at DESC, id DESC);
CREATE INDEX cc_billing_subscription_customer_idx ON cc_billing_subscription (customer_id, status);
CREATE INDEX cc_billing_subscription_plan_idx ON cc_billing_subscription (plan_id, status);

CREATE TABLE cc_billing_invoice (
    id                UUID        PRIMARY KEY,
    number            TEXT        NOT NULL UNIQUE,
    subscription_id   UUID        NOT NULL REFERENCES cc_billing_subscription (id),
    customer_id       UUID        NOT NULL REFERENCES cc_platform_customer (id),
    edition_code      TEXT        REFERENCES cc_edition (code),
    plan_code         TEXT        NOT NULL,
    plan_name         TEXT        NOT NULL,
    currency          CHAR(3)     NOT NULL,
    interval          TEXT        NOT NULL CHECK (interval IN ('MONTHLY', 'YEARLY')),
    unit_amount_minor BIGINT      NOT NULL CHECK (unit_amount_minor >= 0),
    quantity          INTEGER     NOT NULL CHECK (quantity >= 1),
    subtotal_minor    BIGINT      NOT NULL CHECK (subtotal_minor >= 0),
    tax_rate_bp       INTEGER     NOT NULL CHECK (tax_rate_bp BETWEEN 0 AND 3000),
    tax_minor         BIGINT      NOT NULL CHECK (tax_minor >= 0),
    total_minor       BIGINT      NOT NULL CHECK (total_minor >= 0),
    period_start      DATE        NOT NULL,
    period_end        DATE        NOT NULL,
    status            TEXT        NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'ISSUED', 'PAID', 'VOID')),
    due_date          DATE,
    issued_at         TIMESTAMPTZ,
    paid_at           TIMESTAMPTZ,
    created_at        TIMESTAMPTZ NOT NULL,
    created_by        UUID        NOT NULL,
    voided_at         TIMESTAMPTZ,
    voided_reason     TEXT,
    CHECK (period_end > period_start),
    CHECK (total_minor = subtotal_minor + tax_minor)
);

-- Une seule facture non annulée par abonnement et par début de période.
CREATE UNIQUE INDEX cc_billing_invoice_period_idx
    ON cc_billing_invoice (subscription_id, period_start) WHERE status <> 'VOID';
CREATE INDEX cc_billing_invoice_list_idx ON cc_billing_invoice (created_at DESC, id DESC);
CREATE INDEX cc_billing_invoice_status_idx ON cc_billing_invoice (status, due_date);
CREATE INDEX cc_billing_invoice_customer_idx ON cc_billing_invoice (customer_id);

CREATE TABLE cc_billing_payment (
    id           UUID        PRIMARY KEY,
    invoice_id   UUID        NOT NULL REFERENCES cc_billing_invoice (id),
    amount_minor BIGINT      NOT NULL CHECK (amount_minor > 0),
    currency     CHAR(3)     NOT NULL,
    method       TEXT        NOT NULL CHECK (method IN ('BANK_TRANSFER', 'CASH', 'CHECK', 'OTHER')),
    reference    TEXT,
    received_on  DATE        NOT NULL,
    note         TEXT,
    recorded_at  TIMESTAMPTZ NOT NULL,
    recorded_by  UUID        NOT NULL
);

CREATE INDEX cc_billing_payment_invoice_idx ON cc_billing_payment (invoice_id, recorded_at);
