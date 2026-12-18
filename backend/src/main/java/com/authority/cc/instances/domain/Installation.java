package com.authority.cc.instances.domain;

import java.time.Instant;
import java.util.UUID;

public record Installation(
        UUID id,
        UUID instanceId,
        String machineFingerprint,
        String publicKey,
        String appVersion,
        String platform,
        String hostname,
        String status,
        Instant enrolledAt,
        Instant lastSeenAt,
        String lastHealth,
        Long lastClockSkewMs,
        Instant revokedAt,
        String revokedReason) {}
