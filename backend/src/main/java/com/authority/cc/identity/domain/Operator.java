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
        Instant createdAt) {

    public static final String STATUS_ACTIVE = "ACTIVE";

    public boolean isActive() {
        return STATUS_ACTIVE.equals(status);
    }
}
