-- V6 — L7 : gouvernance registry par contrat (L7.1) et manifestes de release signés (L7.2).
-- Le registry est un instantané déclaré par installation (écrasé à chaque déclaration) ; le CC
-- n'expose qu'une vue de gouvernance agrégée, sans dupliquer le read model du Runtime.
-- Les manifestes de release sont des documents signés Ed25519 (signature + provenance des
-- artéfacts), sans exécution de déploiement distant.

CREATE TABLE cc_installation_registry (
    installation_id UUID        PRIMARY KEY REFERENCES cc_installation (id),
    instance_id     UUID        NOT NULL REFERENCES cc_managed_instance (id),
    collected_at    TIMESTAMPTZ NOT NULL,
    received_at     TIMESTAMPTZ NOT NULL
);

CREATE INDEX cc_installation_registry_instance_idx ON cc_installation_registry (instance_id);

CREATE TABLE cc_installation_component (
    installation_id UUID NOT NULL REFERENCES cc_installation_registry (installation_id) ON DELETE CASCADE,
    component_key   TEXT NOT NULL,
    version         TEXT NOT NULL,
    PRIMARY KEY (installation_id, component_key)
);

CREATE INDEX cc_installation_component_key_idx ON cc_installation_component (component_key, version);

CREATE TABLE cc_component_governance (
    component_key TEXT        PRIMARY KEY,
    lifecycle     TEXT        NOT NULL CHECK (lifecycle IN ('SUPPORTED', 'DEPRECATED', 'RETIRED')),
    note          TEXT,
    updated_at    TIMESTAMPTZ NOT NULL,
    updated_by    UUID        NOT NULL
);

CREATE TABLE cc_release_manifest (
    id                    UUID        PRIMARY KEY,
    operation_id          UUID        NOT NULL REFERENCES cc_operation (id),
    edition_code          TEXT        REFERENCES cc_edition (code),
    version               TEXT        NOT NULL,
    channel               TEXT        NOT NULL CHECK (channel IN ('STABLE', 'BETA')),
    min_supported_version TEXT,
    notes                 TEXT,
    artifacts             JSONB       NOT NULL DEFAULT '[]'::jsonb,
    manifest_version      INTEGER     NOT NULL DEFAULT 1 CHECK (manifest_version = 1),
    key_id                TEXT        NOT NULL REFERENCES cc_signing_key (key_id),
    document              JSONB       NOT NULL,
    document_hash         TEXT        NOT NULL,
    status                TEXT        NOT NULL DEFAULT 'PUBLISHED' CHECK (status IN ('PUBLISHED', 'REVOKED')),
    published_at          TIMESTAMPTZ NOT NULL,
    published_by          UUID        NOT NULL,
    revoked_at            TIMESTAMPTZ,
    revoked_reason        TEXT
);

CREATE UNIQUE INDEX cc_release_manifest_scope_uidx
    ON cc_release_manifest (coalesce(edition_code, '*'), version, channel);
CREATE INDEX cc_release_manifest_list_idx ON cc_release_manifest (published_at DESC, id DESC);
CREATE INDEX cc_release_manifest_published_idx
    ON cc_release_manifest (edition_code, channel, published_at DESC) WHERE status = 'PUBLISHED';

CREATE TABLE cc_release_event (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    manifest_id UUID        NOT NULL REFERENCES cc_release_manifest (id),
    event_type  TEXT        NOT NULL,
    actor_id    TEXT,
    occurred_at TIMESTAMPTZ NOT NULL,
    metadata    JSONB       NOT NULL DEFAULT '{}'::jsonb
);

CREATE INDEX cc_release_event_manifest_idx ON cc_release_event (manifest_id, occurred_at, id);
