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
        Instant completedAt) {}
