-- V10 — L9.2 : Marketplace & Extension Center (CC-ADR-018) — catalogue d'extensions signées, droits commerciaux.
-- Aucun téléchargement ni exécution de code côté Control Center : distribution de manifestes signés uniquement.

CREATE TABLE cc_marketplace_publisher (
    id               UUID        PRIMARY KEY,
    code             TEXT        NOT NULL UNIQUE CHECK (code ~ '^[a-z][a-z0-9-]{1,39}$'),
    name             TEXT        NOT NULL,
    kind             TEXT        NOT NULL CHECK (kind IN ('OFFICIAL', 'PARTNER')),
    contact_email    TEXT,
    status           TEXT        NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'SUSPENDED')),
    created_at       TIMESTAMPTZ NOT NULL,
    created_by       UUID        NOT NULL,
    suspended_at     TIMESTAMPTZ,
    suspended_reason TEXT
);

CREATE INDEX cc_marketplace_publisher_list_idx ON cc_marketplace_publisher (created_at DESC, id DESC);

CREATE TABLE cc_marketplace_listing (
    id               UUID        PRIMARY KEY,
    publisher_id     UUID        NOT NULL REFERENCES cc_marketplace_publisher (id),
    code             TEXT        NOT NULL UNIQUE CHECK (code ~ '^[a-z][a-z0-9-]{1,39}$'),
    name             TEXT        NOT NULL,
    category         TEXT        NOT NULL CHECK (category IN ('MODULE', 'EXTENSION', 'CONNECTOR', 'TEMPLATE', 'COMPONENT')),
    summary          TEXT        NOT NULL,
    edition_code     TEXT        REFERENCES cc_edition (code),
    status           TEXT        NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'PUBLISHED', 'WITHDRAWN')),
    created_at       TIMESTAMPTZ NOT NULL,
    created_by       UUID        NOT NULL,
    published_at     TIMESTAMPTZ,
    withdrawn_at     TIMESTAMPTZ,
    withdrawn_reason TEXT
);

CREATE INDEX cc_marketplace_listing_list_idx ON cc_marketplace_listing (created_at DESC, id DESC);
CREATE INDEX cc_marketplace_listing_catalog_idx ON cc_marketplace_listing (status, published_at DESC, id DESC);

CREATE TABLE cc_marketplace_version (
    id                     UUID        PRIMARY KEY,
    listing_id             UUID        NOT NULL REFERENCES cc_marketplace_listing (id),
    version                TEXT        NOT NULL,
    min_app_version        TEXT        NOT NULL,
    max_app_version        TEXT,
    artifact_name          TEXT        NOT NULL,
    artifact_sha256        CHAR(64)    NOT NULL CHECK (artifact_sha256 ~ '^[0-9a-f]{64}$'),
    artifact_size_bytes    BIGINT      CHECK (artifact_size_bytes IS NULL OR artifact_size_bytes >= 0),
    release_notes          TEXT,
    security_review_status TEXT        NOT NULL DEFAULT 'PENDING' CHECK (security_review_status IN ('PENDING', 'FAILED', 'PASSED')),
    security_review_note   TEXT,
    security_reviewed_at   TIMESTAMPTZ,
    security_reviewed_by   UUID,
    certification_status   TEXT        NOT NULL DEFAULT 'PENDING' CHECK (certification_status IN ('PENDING', 'CERTIFIED', 'REJECTED')),
    certification_note     TEXT,
    certified_at           TIMESTAMPTZ,
    certified_by           UUID,
    status                 TEXT        NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'PUBLISHED', 'WITHDRAWN')),
    created_at             TIMESTAMPTZ NOT NULL,
    created_by             UUID        NOT NULL,
    published_at           TIMESTAMPTZ,
    withdrawn_at           TIMESTAMPTZ,
    withdrawn_reason       TEXT,
    document               JSONB,
    document_hash          TEXT,
    key_id                 TEXT        REFERENCES cc_signing_key (key_id),
    UNIQUE (listing_id, version),
    CHECK (status <> 'PUBLISHED' OR (document IS NOT NULL AND document_hash IS NOT NULL AND key_id IS NOT NULL))
);

CREATE INDEX cc_marketplace_version_listing_idx ON cc_marketplace_version (listing_id, created_at DESC, id DESC);
CREATE INDEX cc_marketplace_version_publish_idx ON cc_marketplace_version (listing_id, status, published_at DESC);

CREATE TABLE cc_marketplace_grant (
    id             UUID        PRIMARY KEY,
    listing_id     UUID        NOT NULL REFERENCES cc_marketplace_listing (id),
    customer_id    UUID        NOT NULL REFERENCES cc_platform_customer (id),
    instance_id    UUID        REFERENCES cc_managed_instance (id),
    plan_id        UUID        REFERENCES cc_billing_plan (id),
    status         TEXT        NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'REVOKED')),
    granted_at     TIMESTAMPTZ NOT NULL,
    granted_by     UUID        NOT NULL,
    expires_at     TIMESTAMPTZ,
    revoked_at     TIMESTAMPTZ,
    revoked_reason TEXT
);

CREATE INDEX cc_marketplace_grant_list_idx ON cc_marketplace_grant (granted_at DESC, id DESC);
CREATE INDEX cc_marketplace_grant_lookup_idx ON cc_marketplace_grant (listing_id, customer_id, status);
