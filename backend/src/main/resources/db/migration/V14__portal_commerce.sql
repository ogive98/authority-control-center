-- V14 — L13 : portail public, commerce Stripe et provisioning automatique.
-- Aucune donnée de carte n'est stockée : seuls l'identifiant de session Stripe et l'URL de paiement hébergée sont conservés.

ALTER TABLE cc_billing_payment DROP CONSTRAINT IF EXISTS cc_billing_payment_method_check;
ALTER TABLE cc_billing_payment
    ADD CONSTRAINT cc_billing_payment_method_check
    CHECK (method IN ('BANK_TRANSFER', 'CASH', 'CHECK', 'OTHER', 'CARD'));

CREATE TABLE cc_portal_account (
    id            UUID        PRIMARY KEY,
    customer_id   UUID        NOT NULL REFERENCES cc_platform_customer (id),
    email         TEXT        NOT NULL UNIQUE,
    password_hash TEXT        NOT NULL,
    display_name  TEXT        NOT NULL,
    status        TEXT        NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'DISABLED')),
    created_at    TIMESTAMPTZ NOT NULL,
    last_login_at TIMESTAMPTZ
);

CREATE INDEX cc_portal_account_customer_idx ON cc_portal_account (customer_id);

CREATE TABLE cc_portal_session (
    id          UUID        PRIMARY KEY,
    account_id  UUID        NOT NULL REFERENCES cc_portal_account (id),
    token_hash  TEXT        NOT NULL UNIQUE,
    csrf_hash   TEXT        NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL,
    expires_at  TIMESTAMPTZ NOT NULL,
    revoked_at  TIMESTAMPTZ,
    ip_address  TEXT,
    user_agent  TEXT
);

CREATE INDEX cc_portal_session_account_idx ON cc_portal_session (account_id, expires_at);

CREATE TABLE cc_portal_checkout (
    id                  UUID        PRIMARY KEY,
    account_id          UUID        NOT NULL REFERENCES cc_portal_account (id),
    customer_id         UUID        NOT NULL REFERENCES cc_platform_customer (id),
    plan_id             UUID        NOT NULL REFERENCES cc_billing_plan (id),
    plan_code           TEXT        NOT NULL,
    plan_name           TEXT        NOT NULL,
    edition_code        TEXT        NOT NULL REFERENCES cc_edition (code),
    instance_name       TEXT        NOT NULL,
    currency            CHAR(3)     NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    interval            TEXT        NOT NULL CHECK (interval IN ('MONTHLY', 'YEARLY')),
    unit_amount_minor   BIGINT      NOT NULL CHECK (unit_amount_minor >= 0),
    tax_rate_bp         INTEGER     NOT NULL CHECK (tax_rate_bp BETWEEN 0 AND 3000),
    quantity            INTEGER     NOT NULL CHECK (quantity BETWEEN 1 AND 1000),
    subtotal_minor      BIGINT      NOT NULL CHECK (subtotal_minor >= 0),
    tax_minor           BIGINT      NOT NULL CHECK (tax_minor >= 0),
    total_minor         BIGINT      NOT NULL CHECK (total_minor >= 0),
    period_start        DATE        NOT NULL,
    period_end          DATE        NOT NULL,
    status              TEXT        NOT NULL DEFAULT 'PENDING'
                                    CHECK (status IN ('PENDING', 'COMPLETED', 'CANCELLED', 'FAILED')),
    provider            TEXT        NOT NULL CHECK (provider IN ('STRIPE', 'MANUAL')),
    provider_session_id TEXT,
    payment_url         TEXT,
    payment_reference   TEXT,
    subscription_id     UUID        REFERENCES cc_billing_subscription (id),
    invoice_id          UUID        REFERENCES cc_billing_invoice (id),
    instance_id         UUID        REFERENCES cc_managed_instance (id),
    license_id          UUID        REFERENCES cc_license (id),
    created_at          TIMESTAMPTZ NOT NULL,
    updated_at          TIMESTAMPTZ NOT NULL,
    completed_at        TIMESTAMPTZ,
    cancelled_at        TIMESTAMPTZ,
    CHECK (period_end > period_start),
    CHECK (total_minor = subtotal_minor + tax_minor)
);

CREATE UNIQUE INDEX cc_portal_checkout_provider_session_idx
    ON cc_portal_checkout (provider, provider_session_id) WHERE provider_session_id IS NOT NULL;
CREATE INDEX cc_portal_checkout_account_idx ON cc_portal_checkout (account_id, created_at DESC);
CREATE INDEX cc_portal_checkout_status_idx ON cc_portal_checkout (status, created_at DESC);

CREATE TABLE cc_portal_payment_event (
    id           UUID        PRIMARY KEY,
    provider     TEXT        NOT NULL,
    event_id     TEXT        NOT NULL,
    event_type   TEXT        NOT NULL,
    checkout_id  UUID        REFERENCES cc_portal_checkout (id),
    status       TEXT        NOT NULL CHECK (status IN ('PROCESSED', 'IGNORED', 'REJECTED')),
    detail       TEXT,
    received_at  TIMESTAMPTZ NOT NULL,
    processed_at TIMESTAMPTZ,
    UNIQUE (provider, event_id)
);

CREATE INDEX cc_portal_payment_event_checkout_idx ON cc_portal_payment_event (checkout_id);
