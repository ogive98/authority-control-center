-- V12 — multi-opérateurs et séparation des tâches (CC-ADR-021) :
-- double contrôle des actions d'administration sensibles (réutilisation de cc_operation)
-- et plafond de sessions. Migration additive : V1–V11 inchangées, colonnes nullables.

ALTER TABLE cc_operation
    ADD COLUMN decided_by      UUID REFERENCES cc_operator (id),
    ADD COLUMN decided_at      TIMESTAMPTZ,
    ADD COLUMN decision_reason TEXT,
    ADD COLUMN expires_at      TIMESTAMPTZ,
    ADD COLUMN payload_hash    TEXT,
    ADD COLUMN payload_summary JSONB;

ALTER TABLE cc_operation DROP CONSTRAINT cc_operation_approval_state_check;
ALTER TABLE cc_operation ADD CONSTRAINT cc_operation_approval_state_check
    CHECK (approval_state IN ('NOT_REQUIRED', 'PENDING_APPROVAL', 'APPROVED', 'REJECTED', 'CANCELLED', 'EXPIRED'));

CREATE INDEX cc_operation_pending_idx
    ON cc_operation (expires_at)
    WHERE completed_at IS NULL AND approval_state IN ('PENDING_APPROVAL', 'APPROVED');

CREATE INDEX cc_operator_session_active_idx
    ON cc_operator_session (operator_id, created_at)
    WHERE revoked_at IS NULL;
