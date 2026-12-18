package com.authority.cc.operations.application;

import com.authority.cc.operations.domain.Operation;
import com.authority.cc.operations.infrastructure.persistence.OperationStore;
import com.authority.cc.shared.error.ApiException;
import com.authority.cc.shared.request.CorrelationContext;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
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
                now);
        store.insert(operation);
        return operation;
    }

    public Optional<Operation> findByIdempotencyKey(String key) {
        return store.findByIdempotencyKey(key);
    }

    public Operation requireById(UUID id) {
        return store.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Operation not found"));
    }
}
