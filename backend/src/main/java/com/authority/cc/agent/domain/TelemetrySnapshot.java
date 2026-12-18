package com.authority.cc.agent.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Dernier instantané de télémétrie accepté pour une installation. */
public record TelemetrySnapshot(
        UUID installationId,
        UUID instanceId,
        String appVersion,
        String health,
        List<Map<String, Object>> components,
        Map<String, Object> metrics,
        Instant collectedAt,
        Instant receivedAt,
        Long clockSkewMs) {}
