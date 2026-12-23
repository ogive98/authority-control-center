package com.authority.cc.identity.application;

import com.authority.cc.identity.domain.ApprovalPayload;
import com.authority.cc.identity.domain.ApprovalPolicy;
import com.authority.cc.identity.domain.ApprovalPolicy.ExistingOutcome;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.identity.infrastructure.persistence.OperatorStore;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.operations.domain.Operation;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.crypto.CanonicalJson;
import com.authority.cc.shared.crypto.Hashing;
import com.authority.cc.shared.error.ApiException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** Double contrôle des actions d'administration sensibles (R-05, CC-ADR-021). */
@Service
public class ApprovalService {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final OperationService operations;
    private final OperatorStore operatorStore;
    private final StepUpService stepUp;
    private final AuditService audit;
    private final ApprovalExpiryService expiry;
    private final ObjectMapper json;
    private final Duration approvalTtl;

    public ApprovalService(
            OperationService operations,
            OperatorStore operatorStore,
            StepUpService stepUp,
            AuditService audit,
            ApprovalExpiryService expiry,
            ObjectMapper json,
            @Value("${cc.approval.ttl:PT15M}") Duration approvalTtl) {
        this.operations = operations;
        this.operatorStore = operatorStore;
        this.stepUp = stepUp;
        this.audit = audit;
        this.expiry = expiry;
        this.json = json;
        this.approvalTtl = approvalTtl;
    }

    /**
     * Nouvelle demande sensible : en contrôle simple retourne {@code null} (exécution immédiate) ;
     * en double contrôle enregistre l'opération en attente et lève {@link ApprovalPendingException}.
     */
    public ApprovalExecution gateNew(
            OperatorPrincipal principal,
            String operationType,
            String targetType,
            String targetId,
            UUID targetOperatorId,
            boolean targetHasAdminRole,
            boolean targetIsActiveAdminOther,
            List<String> requestedRoles,
            Map<String, Object> payloadParams,
            String reason,
            String riskLevel,
            String idempotencyKey) {
        long activeAdmins = operatorStore.countActiveAdmins();
        if (!ApprovalPolicy.dualControlRequired(activeAdmins, operationType, targetHasAdminRole, requestedRoles)) {
            return null;
        }
        if (ApprovalPolicy.eligibleApproverCount(activeAdmins, targetIsActiveAdminOther) < 1) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "CC.APPROVAL_UNAVAILABLE",
                    "No eligible second administrator is available to approve this operation");
        }
        Instant now = now();
        Instant expiresAt = now.plus(approvalTtl);
        String payloadHash = ApprovalPayload.hash(
                operationType, targetType, targetId, principal.operatorId(), reason, payloadParams);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("operationType", operationType);
        summary.put("targetType", targetType);
        if (targetId != null) {
            summary.put("targetId", targetId);
        }
        summary.put("requestedBy", principal.operatorId().toString());
        summary.put("reason", reason);
        summary.put("approvalMode", ApprovalPolicy.DUAL_CONTROL);
        if (payloadParams != null) {
            for (Map.Entry<String, Object> entry : payloadParams.entrySet()) {
                summary.putIfAbsent(entry.getKey(), entry.getValue());
            }
        }
        Operation op = operations.recordPending(
                operationType,
                targetType,
                targetId,
                principal.operatorId(),
                reason,
                riskLevel,
                idempotencyKey,
                expiresAt,
                payloadHash,
                CanonicalJson.of(summary));
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("operationId", op.id().toString());
        metadata.put("operationType", operationType);
        metadata.put("targetType", targetType);
        if (targetId != null) {
            metadata.put("targetId", targetId);
        }
        metadata.put("riskLevel", riskLevel);
        metadata.put("expiresAt", expiresAt.toString());
        metadata.put("approvalMode", ApprovalPolicy.DUAL_CONTROL);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "APPROVAL_REQUESTED",
                "OPERATION",
                op.id().toString(),
                metadata);
        throw new ApprovalPendingException(new ApprovalPending(op.id(), operationType, ApprovalPolicy.STATE_PENDING, expiresAt));
    }

    /** Rejoue, attend, refuse ou autorise l'exécution d'une opération existante (clé d'idempotence). */
    public Relaunch relaunch(
            OperatorPrincipal principal,
            Operation existing,
            String operationType,
            String targetId,
            Map<String, Object> payloadParams,
            String rawReason,
            String stepUpCode) {
        if (!operationType.equals(existing.operationType())) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotency key already used for another operation");
        }
        Instant now = now();
        boolean completed = existing.isCompleted();
        boolean expired = existing.isExpiredAt(now);
        boolean awaitingDecision = !completed
                && (ApprovalPolicy.STATE_PENDING.equals(existing.approvalState())
                        || ApprovalPolicy.STATE_APPROVED.equals(existing.approvalState()));
        boolean payloadMatch = true;
        if (awaitingDecision) {
            String normalizedReason = rawReason == null ? "" : rawReason.trim();
            String expected = ApprovalPayload.hash(
                    existing.operationType(),
                    existing.targetType(),
                    existing.targetId(),
                    existing.requestedBy(),
                    normalizedReason,
                    payloadParams);
            payloadMatch = Hashing.constantTimeEquals(expected, existing.payloadHash());
        }
        boolean sameRequester = principal.operatorId().equals(existing.requestedBy());
        boolean sameTarget = existing.targetId() == null
                ? targetId == null
                : existing.targetId().equals(targetId);
        ExistingOutcome outcome = ApprovalPolicy.classifyExisting(
                existing.approvalState(), completed, expired, sameRequester, sameTarget, payloadMatch);
        switch (outcome) {
            case REPLAY:
                return new Relaunch(existing, null);
            case PENDING:
                throw new ApprovalPendingException(new ApprovalPending(
                        existing.id(), existing.operationType(), ApprovalPolicy.STATE_PENDING, existing.expiresAt()));
            case EXECUTE:
                stepUp.requireValid(principal.operatorId(), stepUpCode);
                return new Relaunch(null, new ApprovalExecution(existing.id(), existing.decidedBy()));
            case PAYLOAD_MISMATCH:
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "CC.APPROVAL_PAYLOAD_MISMATCH",
                        "Request payload differs from the approved request");
            case APPROVAL_EXPIRED:
                expiry.expireIfDue(existing, now);
                throw new ApiException(HttpStatus.CONFLICT, "CC.APPROVAL_EXPIRED", "Approval request has expired");
            case APPROVAL_REJECTED:
                throw new ApiException(
                        HttpStatus.CONFLICT, "CC.APPROVAL_REJECTED", "Approval request was rejected");
            case APPROVAL_CANCELLED:
                throw new ApiException(
                        HttpStatus.CONFLICT, "CC.APPROVAL_CANCELLED", "Approval request was cancelled");
            default:
                throw new ApiException(
                        HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotency key already used for another operation");
        }
    }

    /** Enregistre le résultat (contrôle simple) ou consomme l'approbation (double contrôle, usage unique). */
    public Recorded recordOutcome(
            String operationType,
            String targetType,
            String targetId,
            UUID requestedBy,
            String reason,
            String riskLevel,
            String idempotencyKey,
            String resultReference,
            boolean sensitive,
            ApprovalExecution execution,
            Instant now) {
        if (execution != null) {
            Operation completed = operations.complete(execution.operationId(), targetId, resultReference, now);
            Map<String, String> trace = new LinkedHashMap<>();
            trace.put("operationId", completed.id().toString());
            trace.put("approvalMode", ApprovalPolicy.DUAL_CONTROL);
            trace.put("approvalOperationId", completed.id().toString());
            trace.put("approverOperatorId", execution.approverOperatorId().toString());
            return new Recorded(completed, trace);
        }
        Operation recorded = operations.record(
                operationType, targetType, targetId, requestedBy, reason, riskLevel, idempotencyKey, resultReference);
        Map<String, String> trace = new LinkedHashMap<>();
        trace.put("operationId", recorded.id().toString());
        if (sensitive) {
            trace.put("approvalMode", ApprovalPolicy.SINGLE_OPERATOR);
            operations.annotatePayloadSummary(
                    recorded.id(), CanonicalJson.of(Map.of("approvalMode", ApprovalPolicy.SINGLE_OPERATOR)));
        }
        return new Recorded(recorded, trace);
    }

    public ApprovalPage listApprovals(
            OperatorPrincipal principal, String rawState, UUID cursor, int limit) {
        OperatorGuard.requireAdmin(principal);
        String state = rawState == null || rawState.isBlank() ? ApprovalPolicy.STATE_PENDING : rawState.trim();
        if (!ApprovalPolicy.STATE_PENDING.equals(state) && !ApprovalPolicy.STATE_APPROVED.equals(state)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "state must be PENDING_APPROVAL or APPROVED");
        }
        int bounded = Math.max(1, Math.min(limit, 100));
        List<Operation> rows = operations.listApprovals(state, cursor, bounded + 1);
        boolean hasMore = rows.size() > bounded;
        List<Operation> page = hasMore ? rows.subList(0, bounded) : rows;
        List<ApprovalView> items = new ArrayList<>();
        Instant now = now();
        for (Operation op : page) {
            if (op.isExpiredAt(now)) {
                expiry.expireIfDue(op, now);
                continue;
            }
            items.add(toView(op));
        }
        String next = hasMore ? page.get(page.size() - 1).id().toString() : null;
        return new ApprovalPage(items, next);
    }

    public ApprovalView getApproval(OperatorPrincipal principal, UUID operationId) {
        OperatorGuard.requireAdmin(principal);
        Operation op = operations.requireById(operationId);
        Instant now = now();
        if (op.isExpiredAt(now)) {
            expiry.expireIfDue(op, now);
            op = operations.requireById(operationId);
        }
        return toView(op);
    }

    @Transactional
    public ApprovalView approve(
            OperatorPrincipal approver, UUID operationId, String rawReason, String stepUpCode, String idempotencyKey) {
        OperatorGuard.requireAdmin(approver);
        requireIdempotencyKey(idempotencyKey);
        Operation op = operations.requireById(operationId);
        Instant now = now();
        if (op.isExpiredAt(now)) {
            expiry.expireIfDue(op, now);
            throw new ApiException(HttpStatus.CONFLICT, "CC.APPROVAL_EXPIRED", "Approval request has expired");
        }
        if (ApprovalPolicy.STATE_APPROVED.equals(op.approvalState())
                && !op.isCompleted()
                && approver.operatorId().equals(op.decidedBy())) {
            return toView(op);
        }
        if (!ApprovalPolicy.STATE_PENDING.equals(op.approvalState()) || op.isCompleted()) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Operation is not pending approval");
        }
        requireEligibleApprover(approver, op);
        stepUp.requireValid(approver.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        Operation updated = operations.approve(operationId, approver.operatorId(), reason, now);
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("operationId", op.id().toString());
        metadata.put("operationType", op.operationType());
        metadata.put("requestedBy", op.requestedBy().toString());
        metadata.put("approverOperatorId", approver.operatorId().toString());
        metadata.put("decisionReason", reason);
        audit.append(
                "OPERATOR",
                approver.operatorId().toString(),
                "APPROVAL_GRANTED",
                "OPERATION",
                op.id().toString(),
                metadata);
        return toView(updated);
    }

    @Transactional
    public ApprovalView reject(
            OperatorPrincipal approver, UUID operationId, String rawReason, String stepUpCode, String idempotencyKey) {
        OperatorGuard.requireAdmin(approver);
        requireIdempotencyKey(idempotencyKey);
        Operation op = operations.requireById(operationId);
        Instant now = now();
        if (op.isExpiredAt(now)) {
            expiry.expireIfDue(op, now);
            throw new ApiException(HttpStatus.CONFLICT, "CC.APPROVAL_EXPIRED", "Approval request has expired");
        }
        if (ApprovalPolicy.STATE_REJECTED.equals(op.approvalState())
                && approver.operatorId().equals(op.decidedBy())) {
            return toView(op);
        }
        if (!ApprovalPolicy.STATE_PENDING.equals(op.approvalState()) || op.isCompleted()) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Operation is not pending approval");
        }
        requireEligibleApprover(approver, op);
        stepUp.requireValid(approver.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        Operation updated = operations.reject(operationId, approver.operatorId(), reason, now);
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("operationId", op.id().toString());
        metadata.put("operationType", op.operationType());
        metadata.put("requestedBy", op.requestedBy().toString());
        metadata.put("approverOperatorId", approver.operatorId().toString());
        metadata.put("decisionReason", reason);
        audit.append(
                "OPERATOR",
                approver.operatorId().toString(),
                "APPROVAL_REJECTED",
                "OPERATION",
                op.id().toString(),
                metadata);
        return toView(updated);
    }

    @Transactional
    public ApprovalView cancel(OperatorPrincipal principal, UUID operationId, String idempotencyKey) {
        OperatorGuard.requireAdmin(principal);
        requireIdempotencyKey(idempotencyKey);
        Operation op = operations.requireById(operationId);
        if (!principal.operatorId().equals(op.requestedBy())) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "CC.APPROVAL_FORBIDDEN", "Only the requester can cancel this request");
        }
        if (ApprovalPolicy.STATE_CANCELLED.equals(op.approvalState())) {
            return toView(op);
        }
        Instant now = now();
        if (op.isExpiredAt(now)) {
            expiry.expireIfDue(op, now);
            throw new ApiException(HttpStatus.CONFLICT, "CC.APPROVAL_EXPIRED", "Approval request has expired");
        }
        if (!ApprovalPolicy.STATE_PENDING.equals(op.approvalState()) || op.isCompleted()) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Operation is not pending approval");
        }
        Operation updated = operations.cancel(operationId, principal.operatorId(), now);
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("operationId", op.id().toString());
        metadata.put("operationType", op.operationType());
        metadata.put("requestedBy", op.requestedBy().toString());
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "APPROVAL_CANCELLED",
                "OPERATION",
                op.id().toString(),
                metadata);
        return toView(updated);
    }

    private void requireEligibleApprover(OperatorPrincipal approver, Operation op) {
        UUID targetOperatorId = "OPERATOR".equals(op.targetType()) && op.targetId() != null
                ? UUID.fromString(op.targetId())
                : null;
        if (!ApprovalPolicy.isEligibleApprover(op.requestedBy(), approver.operatorId(), targetOperatorId)) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "CC.APPROVAL_FORBIDDEN",
                    "Approver must be a distinct administrator from requester and target");
        }
    }

    private ApprovalView toView(Operation op) {
        Map<String, Object> summary = Map.of();
        if (op.payloadSummary() != null && !op.payloadSummary().isBlank()) {
            try {
                summary = json.readValue(op.payloadSummary(), MAP_TYPE);
            } catch (Exception e) {
                summary = Map.of();
            }
        }
        return new ApprovalView(
                op.id(),
                op.operationType(),
                op.targetType(),
                op.targetId(),
                op.requestedBy(),
                op.requestedAt(),
                op.reason(),
                op.riskLevel(),
                op.approvalState(),
                op.executionState(),
                op.expiresAt(),
                op.decidedBy(),
                op.decidedAt(),
                op.decisionReason(),
                summary);
    }

    private static String requireReason(String raw) {
        String reason = raw == null ? "" : raw.trim();
        if (reason.length() < 8 || reason.length() > 500) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "reason must contain 8 to 500 characters");
        }
        return reason;
    }

    private static void requireIdempotencyKey(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.IDEMPOTENCY_REQUIRED", "Idempotency-Key header is required");
        }
        if (raw.trim().length() > 200) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Idempotency-Key is too long");
        }
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    public record ApprovalExecution(UUID operationId, UUID approverOperatorId) {}

    public record Relaunch(Operation replay, ApprovalExecution execution) {
        public boolean isReplay() {
            return replay != null;
        }
    }

    public record Recorded(Operation operation, Map<String, String> auditTrace) {}

    public record ApprovalView(
            UUID operationId,
            String operationType,
            String targetType,
            String targetId,
            UUID requestedBy,
            Instant requestedAt,
            String reason,
            String riskLevel,
            String approvalState,
            String executionState,
            Instant expiresAt,
            UUID decidedBy,
            Instant decidedAt,
            String decisionReason,
            Map<String, Object> payloadSummary) {}

    public record ApprovalPage(List<ApprovalView> items, String nextCursor) {}
}
