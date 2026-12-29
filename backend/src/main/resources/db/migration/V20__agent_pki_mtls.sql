-- V20 — cycle de vie PKI et mTLS des agents (L26, CC-ADR-036) :
-- certificats X.509 émis par la CA du Control Center pour une installation,
-- rotation et révocation immédiate. La clé privée de la CA et celle du serveur
-- restent hors base (fichiers protégés par l'OS, R-12). Expansive uniquement.

CREATE TABLE cc_agent_certificate (
    id                 UUID PRIMARY KEY,
    installation_id    UUID NOT NULL REFERENCES cc_installation (id),
    serial_number      TEXT NOT NULL UNIQUE,
    subject_dn         TEXT NOT NULL,
    public_key_spki    TEXT NOT NULL,
    certificate_pem    TEXT NOT NULL,
    fingerprint_sha256 TEXT NOT NULL,
    status             TEXT NOT NULL CHECK (status IN ('ACTIVE', 'REVOKED', 'EXPIRED')),
    issued_at          TIMESTAMPTZ NOT NULL,
    expires_at         TIMESTAMPTZ NOT NULL,
    revoked_at         TIMESTAMPTZ,
    revocation_reason  TEXT,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX cc_agent_certificate_installation_idx
    ON cc_agent_certificate (installation_id, issued_at DESC);

CREATE UNIQUE INDEX cc_agent_certificate_active_idx
    ON cc_agent_certificate (installation_id) WHERE status = 'ACTIVE';

CREATE INDEX cc_agent_certificate_fingerprint_idx
    ON cc_agent_certificate (fingerprint_sha256);

COMMENT ON TABLE cc_agent_certificate IS
    'Certificats X.509 d''installation émis par la CA du Control Center (L26) : rotation et révocation immédiate, aucune clé privée stockée';
