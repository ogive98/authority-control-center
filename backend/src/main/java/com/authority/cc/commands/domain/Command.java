package com.authority.cc.commands.domain;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public record Command(
        UUID id,
        UUID operationId,
        UUID installationId,
        UUID instanceId,
        String commandType,
        int schemaVersion,
        Instant issuedAt,
        Instant expiresAt,
        String nonce,
        String idempotencyKey,
        Map<String, Object> parameters,
        Map<String, Object> policyContext,
        String keyId,
        Map<String, Object> document,
        String documentHash,
        String status,
        Instant deliveredAt,
        Instant completedAt,
        Map<String, Object> result,
        UUID createdBy,
        Instant createdAt) {

    public String effectiveStatus(Instant now) {
        return CommandTypes.effectiveStatus(status, expiresAt, now);
    }
}
