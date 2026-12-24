-- V15 — L14 : fournisseur d'identité OIDC/OAuth2 client, MFA portail et authenticité logicielle.
-- Additif : comptes portail (colonnes MFA), clients OIDC, codes d'autorisation et jetons de rafraîchissement.

ALTER TABLE cc_portal_account ADD COLUMN mfa_totp_secret_enc TEXT;
ALTER TABLE cc_portal_account ADD COLUMN mfa_enabled BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE cc_portal_account ADD COLUMN mfa_enabled_at TIMESTAMPTZ;

CREATE TABLE cc_oidc_client (
    id                        UUID        PRIMARY KEY,
    client_id                 TEXT        NOT NULL UNIQUE,
    client_secret_hash        TEXT,
    name                      TEXT        NOT NULL,
    client_type               TEXT        NOT NULL CHECK (client_type IN ('PUBLIC', 'CONFIDENTIAL')),
    edition_code              TEXT        REFERENCES cc_edition (code),
    redirect_uris             JSONB       NOT NULL DEFAULT '[]'::jsonb,
    post_logout_redirect_uris JSONB       NOT NULL DEFAULT '[]'::jsonb,
    scopes                    JSONB       NOT NULL DEFAULT '[]'::jsonb,
    status                    TEXT        NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'DISABLED')),
    created_at                TIMESTAMPTZ NOT NULL,
    created_by                UUID        NOT NULL,
    updated_at                TIMESTAMPTZ NOT NULL,
    updated_by                UUID,
    disabled_at               TIMESTAMPTZ,
    disabled_reason           TEXT,
    CHECK (
        (client_type = 'PUBLIC' AND client_secret_hash IS NULL)
        OR (client_type = 'CONFIDENTIAL' AND client_secret_hash IS NOT NULL)
    )
);

CREATE INDEX cc_oidc_client_edition_idx ON cc_oidc_client (edition_code);

CREATE TABLE cc_oidc_auth_code (
    code_hash             TEXT        PRIMARY KEY,
    client_id             UUID        NOT NULL REFERENCES cc_oidc_client (id),
    account_id            UUID        NOT NULL REFERENCES cc_portal_account (id),
    redirect_uri          TEXT        NOT NULL,
    scope                 TEXT        NOT NULL,
    code_challenge        TEXT        NOT NULL,
    code_challenge_method TEXT        NOT NULL DEFAULT 'S256' CHECK (code_challenge_method = 'S256'),
    nonce                 TEXT,
    auth_time             TIMESTAMPTZ NOT NULL,
    created_at            TIMESTAMPTZ NOT NULL,
    expires_at            TIMESTAMPTZ NOT NULL,
    consumed_at           TIMESTAMPTZ,
    ip_address            TEXT,
    user_agent            TEXT
);

CREATE INDEX cc_oidc_auth_code_account_idx ON cc_oidc_auth_code (account_id, expires_at);

CREATE TABLE cc_oidc_refresh_token (
    id          UUID        PRIMARY KEY,
    family_id   UUID        NOT NULL,
    token_hash  TEXT        NOT NULL UNIQUE,
    client_id   UUID        NOT NULL REFERENCES cc_oidc_client (id),
    account_id  UUID        NOT NULL REFERENCES cc_portal_account (id),
    scope       TEXT        NOT NULL,
    auth_time   TIMESTAMPTZ NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL,
    expires_at  TIMESTAMPTZ NOT NULL,
    rotated_at  TIMESTAMPTZ,
    revoked_at  TIMESTAMPTZ,
    replaced_by UUID
);

CREATE INDEX cc_oidc_refresh_family_idx ON cc_oidc_refresh_token (family_id);
CREATE INDEX cc_oidc_refresh_account_idx ON cc_oidc_refresh_token (account_id, expires_at);
