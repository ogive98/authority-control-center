package com.authority.cc.portal.domain;

import java.time.Instant;
import java.util.UUID;

public record PortalAccount(
        UUID id,
        UUID customerId,
        String email,
        String passwordHash,
        String displayName,
        String status,
        Instant createdAt,
        Instant lastLoginAt) {

    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_DISABLED = "DISABLED";

    public boolean isActive() {
        return STATUS_ACTIVE.equals(status);
    }
}
