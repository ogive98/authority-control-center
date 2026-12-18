package com.authority.cc.agent.domain;

import java.time.Duration;
import java.time.Instant;

/** Fraîcheur dérivée du dernier contact connu d'une installation (télémétrie ou heartbeat). */
public enum TelemetryFreshness {
    FRESH,
    STALE,
    OFFLINE,
    NONE;

    public static TelemetryFreshness derive(
            Instant lastContactAt, Instant now, Duration staleAfter, Duration offlineAfter) {
        if (lastContactAt == null) {
            return NONE;
        }
        Duration age = Duration.between(lastContactAt, now);
        if (age.isNegative()) {
            age = Duration.ZERO;
        }
        if (age.compareTo(staleAfter) <= 0) {
            return FRESH;
        }
        return age.compareTo(offlineAfter) <= 0 ? STALE : OFFLINE;
    }
}
