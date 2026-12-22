package com.authority.cc.identity.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record Operator(
        UUID id,
        String email,
        String displayName,
        String passwordHash,
        String totpSecretEnc,
        List<String> roles,
        String status,
        Instant createdAt,
        Instant disabledAt,
        String disabledReason,
        boolean mustChangePassword,
        Instant passwordChangedAt) {

    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_DISABLED = "DISABLED";

    public boolean isActive() {
        return STATUS_ACTIVE.equals(status);
    }

    public boolean isAdmin() {
        return roles.stream().anyMatch(role -> OperatorRole.ADMIN.name().equals(role.trim()));
    }
}
