package com.authority.cc.operations.application;

import com.authority.cc.operations.domain.Operation;
import com.authority.cc.operations.infrastructure.persistence.OperationStore;
import com.authority.cc.shared.error.ApiException;
import com.authority.cc.shared.request.CorrelationContext;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class OperationService {

    private final OperationStore store;

    public OperationService(OperationStore store) {
        this.store = store;
    }

    public Operation record(
            String operationType,
            String targetType,
            String targetId,
            UUID requestedBy,
            String reason,
            String riskLevel,
            String idempotencyKey,
            String resultReference) {
        Instant now = now();
        Operation operation = new Operation(
                UUID.randomUUID(),
                operationType,
                targetType,
                targetId,
                requestedBy,
                now,
                reason,
                riskLevel,
                "NOT_REQUIRED",
                "SUCCEEDED",
                idempotencyKey,
                resultReference,
                CorrelationContext.currentId(),
                now,
                null,
                null,
                null,
                null,
                null,
                null);
        store.insert(operation);
        return operation;
    }

    public Operation recordPending(
            String operationType,
            String targetType,
            String targetId,
            UUID requestedBy,
            String reason,
            String riskLevel,
            String idempotencyKey,
            Instant expiresAt,
            String payloadHash,
            String payloadSummary) {
        Instant now = now();
        Operation operation = new Operation(
                UUID.randomUUID(),
                operationType,
                targetType,
                targetId,
                requestedBy,
                now,
                reason,
                riskLevel,
                "PENDING_APPROVAL",
                "PENDING_APPROVAL",
                idempotencyKey,
                null,
                CorrelationContext.currentId(),
                null,
                null,
                null,
                null,
                expiresAt,
                payloadHash,
                payloadSummary);
        store.insert(operation);
        return operation;
    }

    public void annotatePayloadSummary(UUID operationId, String payloadSummary) {
        store.updatePayloadSummary(operationId, payloadSummary);
    }

    public Optional<Operation> findByIdempotencyKey(String key) {
        return store.findByIdempotencyKey(key);
    }

    public Operation requireById(UUID id) {
        return store.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Operation not found"));
    }

    public List<Operation> listApprovals(String approvalState, UUID cursorId, int limit) {
        return store.listApprovals(approvalState, cursorId, limit);
    }

    public Operation approve(UUID id, UUID decidedBy, String decisionReason, Instant now) {
        if (store.approve(id, decidedBy, decisionReason, now) != 1) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Operation is no longer pending approval");
        }
        return requireById(id);
    }

    public Operation reject(UUID id, UUID decidedBy, String decisionReason, Instant now) {
        if (store.reject(id, decidedBy, decisionReason, now) != 1) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Operation is no longer pending approval");
        }
        return requireById(id);
    }

    public Operation cancel(UUID id, UUID requestedBy, Instant now) {
        if (store.cancel(id, requestedBy, now) != 1) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Operation is no longer pending approval");
        }
        return requireById(id);
    }

    public Operation complete(UUID id, String targetId, String resultReference, Instant now) {
        if (store.complete(id, resultReference, targetId, now) != 1) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Approval is already consumed or not approved");
        }
        return requireById(id);
    }

    public boolean expireIfDue(UUID id, Instant now) {
        return store.expire(id, now) == 1;
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }
}
