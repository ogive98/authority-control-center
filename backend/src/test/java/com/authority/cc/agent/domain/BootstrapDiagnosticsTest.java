package com.authority.cc.agent.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class BootstrapDiagnosticsTest {

    private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");
    private static final Duration STALE_AFTER = Duration.ofHours(24);

    private static BootstrapDiagnostics.State state(
            String status, Long pullSeq, Instant pullAt, Long refusalSeq, Instant refusalAt) {
        return BootstrapDiagnostics.state(status, pullSeq, pullAt, refusalSeq, refusalAt, NOW, STALE_AFTER);
    }

    @Test
    void neverPulledWithoutAnyBootstrapEvent() {
        assertEquals(BootstrapDiagnostics.State.NEVER_PULLED, state("ACTIVE", null, null, null, null));
    }

    @Test
    void revokedInstallationTakesPrecedenceOverHistory() {
        Instant recent = NOW.minusSeconds(60);
        assertEquals(BootstrapDiagnostics.State.REVOKED, state("REVOKED", 10L, recent, 11L, recent));
        assertEquals(BootstrapDiagnostics.State.REVOKED, state("REVOKED", null, null, null, null));
    }

    @Test
    void healthyWhenLastSuccessfulPullIsWithinWindow() {
        Instant pullAt = NOW.minus(Duration.ofHours(1));
        assertEquals(BootstrapDiagnostics.State.HEALTHY, state("ACTIVE", 5L, pullAt, null, null));
        assertEquals(BootstrapDiagnostics.State.HEALTHY, state("ACTIVE", 5L, pullAt, 4L, NOW.minus(Duration.ofHours(2))));
    }

    @Test
    void refusalMoreRecentThanPullWins() {
        Instant pullAt = NOW.minus(Duration.ofHours(2));
        Instant refusalAt = NOW.minus(Duration.ofMinutes(5));
        assertEquals(BootstrapDiagnostics.State.REFUSED, state("ACTIVE", 5L, pullAt, 6L, refusalAt));
        assertEquals(BootstrapDiagnostics.State.REFUSED, state("ACTIVE", null, null, 6L, refusalAt));
    }

    @Test
    void pullAfterRefusalReturnsToHealthy() {
        Instant pullAt = NOW.minus(Duration.ofMinutes(1));
        Instant refusalAt = NOW.minus(Duration.ofHours(2));
        assertEquals(BootstrapDiagnostics.State.HEALTHY, state("ACTIVE", 8L, pullAt, 6L, refusalAt));
    }

    @Test
    void staleWhenLastSuccessfulPullIsOlderThanWindow() {
        Instant pullAt = NOW.minus(Duration.ofHours(25));
        assertEquals(BootstrapDiagnostics.State.STALE, state("ACTIVE", 5L, pullAt, null, null));
        assertEquals(BootstrapDiagnostics.State.STALE, state("ACTIVE", 5L, pullAt, 4L, pullAt.minusSeconds(1)));
    }

    @Test
    void boundaryExactlyAtWindowIsStillHealthy() {
        Instant pullAt = NOW.minus(STALE_AFTER);
        assertEquals(BootstrapDiagnostics.State.HEALTHY, state("ACTIVE", 5L, pullAt, null, null));
    }
}
