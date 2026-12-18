package com.authority.cc.instances.domain;

import java.time.Instant;
import java.util.UUID;

public record EnrollmentToken(
        UUID id,
        UUID instanceId,
        String status,
        Instant expiresAt,
        Instant createdAt,
        Instant usedAt,
        Instant revokedAt) {

    public String effectiveStatus(Instant now) {
        if ("ACTIVE".equals(status) && !expiresAt.isAfter(now)) {
            return "EXPIRED";
        }
        return status;
    }
}
