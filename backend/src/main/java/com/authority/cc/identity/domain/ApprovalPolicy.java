package com.authority.cc.identity.domain;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Politique de séparation des tâches (CC-ADR-021) — logique pure, sans accès au stockage. */
public final class ApprovalPolicy {

    public static final String SINGLE_OPERATOR = "SINGLE_OPERATOR";
    public static final String DUAL_CONTROL = "DUAL_CONTROL";

    public static final String OP_SIGNING_KEY_ROTATE = "SIGNING_KEY_ROTATE";
    public static final String OP_OPERATOR_CREATE = "OPERATOR_CREATE";
    public static final String OP_OPERATOR_ROLES_CHANGE = "OPERATOR_ROLES_CHANGE";
    public static final String OP_OPERATOR_DISABLE = "OPERATOR_DISABLE";
    public static final String OP_OPERATOR_ENABLE = "OPERATOR_ENABLE";
    public static final String OP_OPERATOR_PASSWORD_RESET = "OPERATOR_PASSWORD_RESET";
    public static final String OP_OPERATOR_TOTP_RESET = "OPERATOR_TOTP_RESET";
    public static final String OP_OPERATOR_REVOKE_SESSIONS = "OPERATOR_REVOKE_SESSIONS";

    public static final String STATE_NOT_REQUIRED = "NOT_REQUIRED";
    public static final String STATE_PENDING = "PENDING_APPROVAL";
    public static final String STATE_APPROVED = "APPROVED";
    public static final String STATE_REJECTED = "REJECTED";
    public static final String STATE_CANCELLED = "CANCELLED";
    public static final String STATE_EXPIRED = "EXPIRED";

    private static final int DUAL_CONTROL_THRESHOLD = 2;

    public enum ExistingOutcome {
        REPLAY,
        PENDING,
        EXECUTE,
        PAYLOAD_MISMATCH,
        APPROVAL_EXPIRED,
        APPROVAL_REJECTED,
        APPROVAL_CANCELLED,
        CONFLICT
    }

    private ApprovalPolicy() {}

    public static boolean dualControlEnabled(long activeAdmins) {
        return activeAdmins >= DUAL_CONTROL_THRESHOLD;
    }

    /** Actions d'administration sensibles soumises au double contrôle dès le 2e administrateur actif. */
    public static boolean actionSensitive(
            String operationType, boolean targetHasAdminRole, List<String> requestedRoles) {
        if (operationType == null) {
            return false;
        }
        return switch (operationType) {
            case OP_SIGNING_KEY_ROTATE -> true;
            case OP_OPERATOR_CREATE, OP_OPERATOR_ROLES_CHANGE ->
                    targetHasAdminRole || containsAdmin(requestedRoles);
            case OP_OPERATOR_DISABLE,
                    OP_OPERATOR_ENABLE,
                    OP_OPERATOR_PASSWORD_RESET,
                    OP_OPERATOR_TOTP_RESET,
                    OP_OPERATOR_REVOKE_SESSIONS -> targetHasAdminRole;
            default -> false;
        };
    }

    public static boolean dualControlRequired(
            long activeAdmins,
            String operationType,
            boolean targetHasAdminRole,
            List<String> requestedRoles) {
        return dualControlEnabled(activeAdmins) && actionSensitive(operationType, targetHasAdminRole, requestedRoles);
    }

    /** Administrateurs actifs éligibles comme approbateur, hors demandeur et hors cible active. */
    public static long eligibleApproverCount(long activeAdmins, boolean targetIsActiveAdminOther) {
        return activeAdmins - 1 - (targetIsActiveAdminOther ? 1 : 0);
    }

    public static boolean isEligibleApprover(UUID requesterId, UUID approverId, UUID targetOperatorId) {
        if (requesterId == null || approverId == null) {
            return false;
        }
        if (approverId.equals(requesterId)) {
            return false;
        }
        return targetOperatorId == null || !approverId.equals(targetOperatorId);
    }

    public static boolean removalLeavesNoActiveAdmin(
            boolean targetIsActiveAdmin, boolean nextRolesContainAdmin, long activeAdmins) {
        return targetIsActiveAdmin && !nextRolesContainAdmin && activeAdmins <= 1;
    }

    /** Décide de la suite d'une opération existante retrouvée par sa clé d'idempotence. */
    public static ExistingOutcome classifyExisting(
            String approvalState,
            boolean completed,
            boolean expired,
            boolean sameRequester,
            boolean sameTarget,
            boolean payloadMatch) {
        if (approvalState == null) {
            return ExistingOutcome.CONFLICT;
        }
        if (STATE_NOT_REQUIRED.equals(approvalState)) {
            return completed ? ExistingOutcome.REPLAY : ExistingOutcome.CONFLICT;
        }
        if (STATE_REJECTED.equals(approvalState)) {
            return ExistingOutcome.APPROVAL_REJECTED;
        }
        if (STATE_CANCELLED.equals(approvalState)) {
            return ExistingOutcome.APPROVAL_CANCELLED;
        }
        if (STATE_EXPIRED.equals(approvalState)) {
            return ExistingOutcome.APPROVAL_EXPIRED;
        }
        if (completed) {
            return ExistingOutcome.REPLAY;
        }
        return switch (approvalState) {
            case STATE_PENDING -> {
                if (!payloadMatch) {
                    yield ExistingOutcome.PAYLOAD_MISMATCH;
                }
                yield expired ? ExistingOutcome.APPROVAL_EXPIRED : ExistingOutcome.PENDING;
            }
            case STATE_APPROVED -> {
                if (!payloadMatch) {
                    yield ExistingOutcome.PAYLOAD_MISMATCH;
                }
                if (expired) {
                    yield ExistingOutcome.APPROVAL_EXPIRED;
                }
                yield (!sameRequester || !sameTarget) ? ExistingOutcome.CONFLICT : ExistingOutcome.EXECUTE;
            }
            default -> ExistingOutcome.CONFLICT;
        };
    }

    public static boolean containsAdmin(List<String> roles) {
        if (roles == null) {
            return false;
        }
        for (String role : roles) {
            if (role != null && OperatorRole.ADMIN.name().equals(role.trim().toUpperCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }
}
