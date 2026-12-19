-- V8 — durcissement Gate 6 : clé privée de signature chiffrée au repos (CC-ADR-016).
-- Étape « expand » : la colonne en clair devient nullable, la colonne chiffrée est ajoutée.
-- L'application chiffre chaque clé encore en clair au démarrage puis vide la colonne en clair.
-- La suppression de la colonne en clair est une étape « contract » d'un lot ultérieur.

ALTER TABLE cc_signing_key ALTER COLUMN private_key_pkcs8 DROP NOT NULL;

ALTER TABLE cc_signing_key ADD COLUMN private_key_pkcs8_enc TEXT;

ALTER TABLE cc_signing_key
    ADD CONSTRAINT cc_signing_key_private_key_present
    CHECK (private_key_pkcs8 IS NOT NULL OR private_key_pkcs8_enc IS NOT NULL);

-- Audit en ajout seul pour le rôle applicatif. roles.sql ne peut pas le garantir sur une base
-- vierge : la table n'existe pas encore lorsqu'il s'exécute avant la première migration.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'cc_app') THEN
        REVOKE UPDATE, DELETE, TRUNCATE ON TABLE cc_audit_event FROM cc_app;
    END IF;
END
$$;
