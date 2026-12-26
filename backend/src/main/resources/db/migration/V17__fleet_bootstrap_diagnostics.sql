-- V17 — L18 : diagnostics de flotte du démarrage runtime (CC-ADR-028).
-- Lecture seule sur le journal d'audit existant : aucun nouvel objet métier, aucune donnée nouvelle.
-- Accélère les filtres opérateur par cible et l'agrégation par action des événements de bootstrap.

CREATE INDEX cc_audit_event_target_idx ON cc_audit_event (target_type, target_id, sequence DESC);
CREATE INDEX cc_audit_event_action_idx ON cc_audit_event (action, sequence DESC);
