-- V4 — L5 : entitlements séparés (CC-ADR-004 / CC-ADR-011), squelette RBAC & politiques (activation progressive).
-- La licence reste le droit contractuel ; l'entitlement porte les capacités (modules, limites) dans un document signé distinct.

CREATE TABLE cc_entitlement_assignment (
    id                 UUID        PRIMARY KEY,
    customer_id        UUID        NOT NULL REFERENCES cc_platform_customer (id),
    instance_id        UUID        NOT NULL REFERENCES cc_managed_instance (id),
    edition_code       TEXT        NOT NULL REFERENCES cc_edition (code),
    status             TEXT        NOT NULL DEFAULT 'ASSIGNED' CHECK (status IN ('ASSIGNED', 'REVOKED')),
    effective_from     TIMESTAMPTZ NOT NULL,
    expires_at         TIMESTAMPTZ NOT NULL,
    assignment_version INTEGER     NOT NULL CHECK (assignment_version >= 1),
    key_id             TEXT        NOT NULL REFERENCES cc_signing_key (key_id),
    document           JSONB       NOT NULL,
    document_hash      TEXT        NOT NULL,
    assigned_at        TIMESTAMPTZ NOT NULL,
    assigned_by        UUID        NOT NULL,
    revoked_at         TIMESTAMPTZ,
    revoked_reason     TEXT,
    UNIQUE (instance_id, assignment_version)
);

-- Une seule affectation vivante (ASSIGNED) par instance ; une nouvelle affectation remplace la précédente dans la même transaction.
CREATE UNIQUE INDEX cc_entitlement_assignment_active_idx
    ON cc_entitlement_assignment (instance_id) WHERE status = 'ASSIGNED';
CREATE INDEX cc_entitlement_assignment_edition_idx
    ON cc_entitlement_assignment (edition_code, assigned_at DESC);
CREATE INDEX cc_entitlement_assignment_list_idx
    ON cc_entitlement_assignment (assigned_at DESC, id DESC);

CREATE TABLE cc_entitlement_module (
    assignment_id UUID NOT NULL REFERENCES cc_entitlement_assignment (id),
    module_key    TEXT NOT NULL,
    PRIMARY KEY (assignment_id, module_key)
);

CREATE TABLE cc_entitlement_limit (
    assignment_id UUID   NOT NULL REFERENCES cc_entitlement_assignment (id),
    limit_key     TEXT   NOT NULL,
    limit_value   BIGINT NOT NULL CHECK (limit_value >= 0),
    PRIMARY KEY (assignment_id, limit_key)
);

CREATE TABLE cc_entitlement_event (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    assignment_id UUID        NOT NULL REFERENCES cc_entitlement_assignment (id),
    event_type    TEXT        NOT NULL,
    actor_id      TEXT,
    occurred_at   TIMESTAMPTZ NOT NULL,
    metadata      JSONB       NOT NULL DEFAULT '{}'::jsonb
);

CREATE INDEX cc_entitlement_event_assignment_idx ON cc_entitlement_event (assignment_id, occurred_at);

-- L5.5 — squelette RBAC/ABAC (catalogue fixe, politiques vides ; activation progressive, le runtime opérateur reste sur cc_operator.roles).
CREATE TABLE cc_role (
    code        TEXT PRIMARY KEY,
    description TEXT NOT NULL
);

CREATE TABLE cc_permission (
    code        TEXT PRIMARY KEY,
    description TEXT NOT NULL
);

CREATE TABLE cc_role_permission (
    role_code       TEXT NOT NULL REFERENCES cc_role (code),
    permission_code TEXT NOT NULL REFERENCES cc_permission (code),
    PRIMARY KEY (role_code, permission_code)
);

CREATE TABLE cc_policy (
    id                 UUID        PRIMARY KEY,
    effect             TEXT        NOT NULL CHECK (effect IN ('ALLOW', 'DENY')),
    action             TEXT        NOT NULL,
    subject_condition  JSONB,
    resource_condition JSONB,
    priority           INTEGER     NOT NULL DEFAULT 100,
    active             BOOLEAN     NOT NULL DEFAULT TRUE,
    created_at         TIMESTAMPTZ NOT NULL
);

INSERT INTO cc_role (code, description) VALUES
    ('OPERATOR', 'Opérateur : lecture et écriture des référentiels, licences, entitlements'),
    ('ADMIN', 'Administrateur plateforme : opérateur + administration'),
    ('AUDITOR', 'Auditeur : lecture seule, y compris le journal d''audit');

INSERT INTO cc_permission (code, description) VALUES
    ('read', 'Lire les référentiels et documents'),
    ('create', 'Créer clients, tenants, instances, jetons, licences, affectations'),
    ('update', 'Modifier statuts et référentiels'),
    ('approve', 'Approuver une opération administrative'),
    ('execute', 'Exécuter une opération administrative'),
    ('revoke', 'Révoquer jetons, installations, licences, affectations'),
    ('export', 'Exporter des données');

INSERT INTO cc_role_permission (role_code, permission_code) VALUES
    ('OPERATOR', 'read'),
    ('OPERATOR', 'create'),
    ('OPERATOR', 'update'),
    ('OPERATOR', 'execute'),
    ('OPERATOR', 'revoke'),
    ('ADMIN', 'read'),
    ('ADMIN', 'create'),
    ('ADMIN', 'update'),
    ('ADMIN', 'approve'),
    ('ADMIN', 'execute'),
    ('ADMIN', 'revoke'),
    ('ADMIN', 'export'),
    ('AUDITOR', 'read'),
    ('AUDITOR', 'export');
