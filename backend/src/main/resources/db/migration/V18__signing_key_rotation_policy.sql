-- V18 — durcissement de l'exploitation des clés de signature (L19, CC-ADR-029) :
-- fenêtre de chevauchement explicite après rotation (la clé retirée reste publiée et
-- vérifiable ; overlap_until borne la période pendant laquelle les documents signés
-- avec l'ancienne clé sont attendus en circulation). Expansive uniquement.

ALTER TABLE cc_signing_key ADD COLUMN overlap_until TIMESTAMPTZ;

COMMENT ON COLUMN cc_signing_key.overlap_until IS
    'Fin de la fenêtre de chevauchement après rotation (L19) ; NULL pour les clés jamais retirées ou retirées avant L19';