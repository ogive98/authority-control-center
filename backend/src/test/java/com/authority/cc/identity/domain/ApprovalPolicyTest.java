package com.authority.cc.identity.domain;

import static com.authority.cc.identity.domain.ApprovalPolicy.OP_OPERATOR_CREATE;
import static com.authority.cc.identity.domain.ApprovalPolicy.OP_OPERATOR_DISABLE;
import static com.authority.cc.identity.domain.ApprovalPolicy.OP_OPERATOR_ENABLE;
import static com.authority.cc.identity.domain.ApprovalPolicy.OP_OPERATOR_PASSWORD_RESET;
import static com.authority.cc.identity.domain.ApprovalPolicy.OP_OPERATOR_REVOKE_SESSIONS;
import static com.authority.cc.identity.domain.ApprovalPolicy.OP_OPERATOR_ROLES_CHANGE;
import static com.authority.cc.identity.domain.ApprovalPolicy.OP_OPERATOR_TOTP_RESET;
import static com.authority.cc.identity.domain.ApprovalPolicy.OP_SIGNING_KEY_ROTATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.authority.cc.identity.domain.ApprovalPolicy.ExistingOutcome;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ApprovalPolicyTest {

    @Test
    void dualControlActivatesFromSecondActiveAdmin() {
        assertFalse(ApprovalPolicy.dualControlEnabled(0));
        assertFalse(ApprovalPolicy.dualControlEnabled(1));
        assertTrue(ApprovalPolicy.dualControlEnabled(2));
        assertTrue(ApprovalPolicy.dualControlEnabled(3));
    }

    @Test
    void closedListOfSensitiveActions() {
        assertTrue(ApprovalPolicy.actionSensitive(OP_SIGNING_KEY_ROTATE, false, null));
        assertTrue(ApprovalPolicy.actionSensitive(OP_OPERATOR_CREATE, false, List.of("ADMIN")));
        assertFalse(ApprovalPolicy.actionSensitive(OP_OPERATOR_CREATE, false, List.of("OPERATOR")));
        assertFalse(ApprovalPolicy.actionSensitive(OP_OPERATOR_CREATE, false, List.of("AUDITOR")));
        assertTrue(ApprovalPolicy.actionSensitive(OP_OPERATOR_ROLES_CHANGE, false, List.of("ADMIN")));
        assertTrue(ApprovalPolicy.actionSensitive(OP_OPERATOR_ROLES_CHANGE, true, List.of("OPERATOR")));
        assertFalse(ApprovalPolicy.actionSensitive(OP_OPERATOR_ROLES_CHANGE, false, List.of("AUDITOR")));
        for (String op : List.of(
                OP_OPERATOR_DISABLE,
                OP_OPERATOR_ENABLE,
                OP_OPERATOR_PASSWORD_RESET,
                OP_OPERATOR_TOTP_RESET,
                OP_OPERATOR_REVOKE_SESSIONS)) {
            assertTrue(ApprovalPolicy.actionSensitive(op, true, null), op);
            assertFalse(ApprovalPolicy.actionSensitive(op, false, null), op);
        }
        assertFalse(ApprovalPolicy.actionSensitive("LICENSE_ISSUE", false, List.of("ADMIN")));
        assertFalse(ApprovalPolicy.actionSensitive(null, true, List.of("ADMIN")));
    }

    @Test
    void singleOperatorFallsBackWithoutDualControl() {
        assertFalse(ApprovalPolicy.dualControlRequired(1, OP_SIGNING_KEY_ROTATE, false, null));
        assertFalse(ApprovalPolicy.dualControlRequired(1, OP_OPERATOR_CREATE, false, List.of("ADMIN")));
        assertTrue(ApprovalPolicy.dualControlRequired(2, OP_SIGNING_KEY_ROTATE, false, null));
        assertTrue(ApprovalPolicy.dualControlRequired(2, OP_OPERATOR_CREATE, false, List.of("ADMIN")));
        assertFalse(ApprovalPolicy.dualControlRequired(2, OP_OPERATOR_CREATE, false, List.of("OPERATOR")));
        assertFalse(ApprovalPolicy.dualControlRequired(2, OP_OPERATOR_DISABLE, false, null));
    }

    @Test
    void countsEligibleApproversExcludingRequesterAndTarget() {
        assertEquals(0, ApprovalPolicy.eligibleApproverCount(1, false));
        assertEquals(1, ApprovalPolicy.eligibleApproverCount(2, false));
        assertEquals(0, ApprovalPolicy.eligibleApproverCount(2, true));
        assertEquals(1, ApprovalPolicy.eligibleApproverCount(3, true));
        assertEquals(2, ApprovalPolicy.eligibleApproverCount(3, false));
    }

    @Test
    void approverMustDifferFromRequesterAndTarget() {
        UUID requester = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        assertFalse(ApprovalPolicy.isEligibleApprover(requester, requester, target));
        assertFalse(ApprovalPolicy.isEligibleApprover(requester, target, target));
        assertTrue(ApprovalPolicy.isEligibleApprover(requester, other, target));
        assertTrue(ApprovalPolicy.isEligibleApprover(requester, other, null));
        assertFalse(ApprovalPolicy.isEligibleApprover(requester, null, target));
        assertFalse(ApprovalPolicy.isEligibleApprover(null, other, target));
    }

    @Test
    void lastActiveAdminCannotLoseAdminRole() {
        assertTrue(ApprovalPolicy.removalLeavesNoActiveAdmin(true, false, 1));
        assertFalse(ApprovalPolicy.removalLeavesNoActiveAdmin(true, false, 2));
        assertFalse(ApprovalPolicy.removalLeavesNoActiveAdmin(true, true, 1));
        assertFalse(ApprovalPolicy.removalLeavesNoActiveAdmin(false, false, 1));
    }

    @Test
    void stateMachineClassifiesExistingOperations() {
        assertEquals(ExistingOutcome.CONFLICT, ApprovalPolicy.classifyExisting(null, false, false, true, true, true));
        assertEquals(
                ExistingOutcome.REPLAY,
                ApprovalPolicy.classifyExisting("NOT_REQUIRED", true, false, true, true, true));
        assertEquals(
                ExistingOutcome.CONFLICT,
                ApprovalPolicy.classifyExisting("NOT_REQUIRED", false, false, true, true, true));
        // PENDING → même 202 tant que non expirée et charge identique
        assertEquals(
                ExistingOutcome.PENDING,
                ApprovalPolicy.classifyExisting("PENDING_APPROVAL", false, false, true, true, true));
        assertEquals(
                ExistingOutcome.PAYLOAD_MISMATCH,
                ApprovalPolicy.classifyExisting("PENDING_APPROVAL", false, false, true, true, false));
        assertEquals(
                ExistingOutcome.APPROVAL_EXPIRED,
                ApprovalPolicy.classifyExisting("PENDING_APPROVAL", false, true, true, true, true));
        // APPROVED → exécution par le seul demandeur, usage unique, expiration
        assertEquals(
                ExistingOutcome.EXECUTE,
                ApprovalPolicy.classifyExisting("APPROVED", false, false, true, true, true));
        assertEquals(
                ExistingOutcome.CONFLICT,
                ApprovalPolicy.classifyExisting("APPROVED", false, false, false, true, true));
        assertEquals(
                ExistingOutcome.CONFLICT,
                ApprovalPolicy.classifyExisting("APPROVED", false, false, true, false, true));
        assertEquals(
                ExistingOutcome.PAYLOAD_MISMATCH,
                ApprovalPolicy.classifyExisting("APPROVED", false, false, true, true, false));
        assertEquals(
                ExistingOutcome.APPROVAL_EXPIRED,
                ApprovalPolicy.classifyExisting("APPROVED", false, true, true, true, true));
        // APPROVED complétée (SUCCEEDED) → rejeu du résultat, jamais de seconde exécution
        assertEquals(
                ExistingOutcome.REPLAY,
                ApprovalPolicy.classifyExisting("APPROVED", true, false, false, false, false));
        assertEquals(
                ExistingOutcome.APPROVAL_REJECTED,
                ApprovalPolicy.classifyExisting("REJECTED", true, false, true, true, true));
        assertEquals(
                ExistingOutcome.APPROVAL_CANCELLED,
                ApprovalPolicy.classifyExisting("CANCELLED", true, false, true, true, true));
        assertEquals(
                ExistingOutcome.APPROVAL_EXPIRED,
                ApprovalPolicy.classifyExisting("EXPIRED", true, true, true, true, true));
        assertEquals(
                ExistingOutcome.CONFLICT,
                ApprovalPolicy.classifyExisting("UNKNOWN", false, false, true, true, true));
    }
}
