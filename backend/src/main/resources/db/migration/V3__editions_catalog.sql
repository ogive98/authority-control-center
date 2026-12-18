-- V3 — plateforme unique toutes éditions AUTHORITY (CC-ADR-010) :
-- catalogue d'éditions extensible + dimension edition sur les instances et les licences.

CREATE TABLE cc_edition (
    code        TEXT        PRIMARY KEY,
    label       TEXT        NOT NULL,
    description TEXT,
    status      TEXT        NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'RETIRED')),
    sort_order  INTEGER     NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL
);

INSERT INTO cc_edition (code, label, description, status, sort_order, created_at) VALUES
    ('standard', 'Standard', 'Installation centralisée hébergée, multi-tenant, mises à jour et gestion centralisées.', 'ACTIVE', 10, now()),
    ('standalone', 'Standalone', 'Installation autonome locale (poste ou serveur unique), base et fichiers locaux.', 'ACTIVE', 20, now()),
    ('hybrid', 'Hybrid', 'Plateforme centrale et composants locaux, synchronisation contrôlée, workflows hors ligne.', 'ACTIVE', 30, now()),
    ('pro', 'Pro', 'Socle AUTHORITY PRO (modules, moteurs, entitlements).', 'ACTIVE', 40, now()),
    ('classic', 'Classic', 'AUTHORITY desktop historique 1.0.15 (licence AUTH1, .authupdate) — référencé dans le catalogue ; intégration technique dans un lot dédié.', 'ACTIVE', 50, now());

ALTER TABLE cc_managed_instance ADD COLUMN edition_code TEXT REFERENCES cc_edition (code);
UPDATE cc_managed_instance SET edition_code = 'pro' WHERE edition_code IS NULL;
ALTER TABLE cc_managed_instance ALTER COLUMN edition_code SET NOT NULL;
CREATE INDEX cc_managed_instance_edition_idx ON cc_managed_instance (edition_code, created_at DESC);

ALTER TABLE cc_license ADD COLUMN edition_code TEXT REFERENCES cc_edition (code);
UPDATE cc_license SET edition_code = 'pro' WHERE edition_code IS NULL;
ALTER TABLE cc_license ALTER COLUMN edition_code SET NOT NULL;
CREATE INDEX cc_license_edition_idx ON cc_license (edition_code, issued_at DESC);
