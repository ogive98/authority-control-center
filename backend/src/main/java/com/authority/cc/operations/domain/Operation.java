package com.authority.cc.operations.domain;

import java.time.Instant;
import java.util.UUID;

public record Operation(
        UUID id,
        String operationType,
        String targetType,
        String targetId,
        UUID requestedBy,
        Instant requestedAt,
        String reason,
        String riskLevel,
        String approvalState,
        String executionState,
        String idempotencyKey,
        String resultReference,
        String correlationId,
        Instant completedAt,
        UUID decidedBy,
        Instant decidedAt,
        String decisionReason,
        Instant expiresAt,
        String payloadHash,
        String payloadSummary) {

    public boolean isCompleted() {
        return completedAt != null;
    }

    public boolean isExpiredAt(Instant now) {
        return completedAt == null && expiresAt != null && !expiresAt.isAfter(now);
    }
}
