package com.authority.cc.entitlements.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public record EntitlementAssignment(
        UUID id,
        UUID customerId,
        UUID instanceId,
        String editionCode,
        String status,
        Instant effectiveFrom,
        Instant expiresAt,
        int assignmentVersion,
        String keyId,
        List<String> modules,
        Map<String, Long> limits,
        Map<String, Object> document,
        String documentHash,
        UUID assignedBy,
        Instant assignedAt,
        Instant revokedAt,
        String revokedReason) {

    public boolean isRevoked() {
        return "REVOKED".equals(status);
    }

    public EntitlementState stateAt(Instant now) {
        return EntitlementState.derive(true, isRevoked(), effectiveFrom, expiresAt, now);
    }
}
