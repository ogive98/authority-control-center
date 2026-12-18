package com.authority.cc.supervision.domain;

import com.authority.cc.agent.domain.TelemetryFreshness;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

/** État de connexion d'une installation dérivé du dernier contact (heartbeat, télémétrie, registre). */
public enum ConnectionStates {
    ONLINE,
    STALE,
    OFFLINE,
    NEVER,
    REVOKED;

    public static ConnectionStates derive(
            String installationStatus, Instant lastContactAt, Instant now, Duration staleAfter, Duration offlineAfter) {
        if ("REVOKED".equals(installationStatus)) {
            return REVOKED;
        }
        TelemetryFreshness freshness = TelemetryFreshness.derive(lastContactAt, now, staleAfter, offlineAfter);
        return switch (freshness) {
            case FRESH -> ONLINE;
            case STALE -> STALE;
            case OFFLINE -> OFFLINE;
            case NONE -> NEVER;
        };
    }

    public static ConnectionStates parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public static boolean isValid(String raw) {
        return raw == null || raw.isBlank() || parse(raw) != null;
    }
}
