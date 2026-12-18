package com.authority.cc.licensing.domain;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public record License(
        UUID id,
        UUID customerId,
        UUID instanceId,
        String editionCode,
        String plan,
        String status,
        Instant issuedAt,
        Instant expiresAt,
        int graceDays,
        int licenseVersion,
        String keyId,
        Map<String, Object> document,
        String documentHash,
        UUID createdBy,
        Instant revokedAt,
        String revokedReason) {

    public boolean isRevoked() {
        return "REVOKED".equals(status);
    }
}
