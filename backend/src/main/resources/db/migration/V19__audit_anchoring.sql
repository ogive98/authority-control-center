-- V19 — ancrage périodique signé du journal d'audit (L21, CC-ADR-031) :
-- chaque ancre scelle la tête courante de cc_audit_event (séquence, empreinte, nombre
-- d'événements) et forme une chaîne d'ancres continue (prev_anchor_hash). La signature
-- Ed25519 porte le message canonique de l'ancre. Expansive uniquement.

CREATE TABLE cc_audit_anchor (
    sequence         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    anchor_id        UUID NOT NULL UNIQUE,
    created_at       TIMESTAMPTZ NOT NULL,
    head_sequence    BIGINT NOT NULL,
    head_hash        TEXT NOT NULL,
    event_count      BIGINT NOT NULL,
    prev_anchor_hash TEXT NOT NULL,
    anchor_hash      TEXT NOT NULL,
    key_id           TEXT NOT NULL,
    signature        TEXT NOT NULL,
    trigger_kind     TEXT NOT NULL CHECK (trigger_kind IN ('MANUAL', 'SCHEDULED')),
    actor_id         TEXT,
    reason           TEXT
);

CREATE INDEX cc_audit_anchor_created_at_idx ON cc_audit_anchor (created_at DESC);

COMMENT ON TABLE cc_audit_anchor IS
    'Ancres signées de la tête du journal d''audit (L21) : preuve hors ligne vérifiable avec les clés publiques publiées';
