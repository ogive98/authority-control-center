-- V9 — identité opérateur : révocation, réinitialisation et rotation (CC-ADR-017).
-- Colonnes additives uniquement ; les migrations V1–V8 restent inchangées.

ALTER TABLE cc_operator ADD COLUMN disabled_at TIMESTAMPTZ;
ALTER TABLE cc_operator ADD COLUMN disabled_reason TEXT;
ALTER TABLE cc_operator ADD COLUMN password_changed_at TIMESTAMPTZ;
ALTER TABLE cc_operator ADD COLUMN must_change_password BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE cc_signing_key ADD COLUMN retired_at TIMESTAMPTZ;
ALTER TABLE cc_signing_key ADD COLUMN retired_reason TEXT;
