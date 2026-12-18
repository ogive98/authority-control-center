package com.authority.cc.agent.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class TelemetryFreshnessTest {

    private static final Instant NOW = Instant.parse("2026-12-18T10:00:00Z");
    private static final Duration STALE = Duration.ofMinutes(2);
    private static final Duration OFFLINE = Duration.ofMinutes(5);

    @Test
    void noContactMeansNone() {
        assertEquals(TelemetryFreshness.NONE, TelemetryFreshness.derive(null, NOW, STALE, OFFLINE));
    }

    @Test
    void derivesFreshStaleOffline() {
        assertEquals(TelemetryFreshness.FRESH, TelemetryFreshness.derive(NOW, NOW, STALE, OFFLINE));
        assertEquals(
                TelemetryFreshness.FRESH,
                TelemetryFreshness.derive(NOW.minus(Duration.ofSeconds(120)), NOW, STALE, OFFLINE));
        assertEquals(
                TelemetryFreshness.STALE,
                TelemetryFreshness.derive(NOW.minus(Duration.ofSeconds(121)), NOW, STALE, OFFLINE));
        assertEquals(
                TelemetryFreshness.STALE,
                TelemetryFreshness.derive(NOW.minus(Duration.ofSeconds(300)), NOW, STALE, OFFLINE));
        assertEquals(
                TelemetryFreshness.OFFLINE,
                TelemetryFreshness.derive(NOW.minus(Duration.ofSeconds(301)), NOW, STALE, OFFLINE));
    }

    @Test
    void futureContactIsTreatedAsFresh() {
        assertEquals(
                TelemetryFreshness.FRESH,
                TelemetryFreshness.derive(NOW.plus(Duration.ofMinutes(1)), NOW, STALE, OFFLINE));
    }
}
