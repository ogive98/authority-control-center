package com.authority.cc.supervision.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class ConnectionStatesTest {

    private static final Instant NOW = Instant.parse("2026-12-18T12:00:00Z");
    private static final Duration STALE = Duration.ofMinutes(2);
    private static final Duration OFFLINE = Duration.ofMinutes(5);

    @Test
    void revokedStatusWinsOverContact() {
        assertEquals(
                ConnectionStates.REVOKED,
                ConnectionStates.derive("REVOKED", NOW.minusSeconds(10), NOW, STALE, OFFLINE));
        assertEquals(
                ConnectionStates.REVOKED,
                ConnectionStates.derive("REVOKED", null, NOW, STALE, OFFLINE));
    }

    @Test
    void activeStatusFollowsTelemetryFreshness() {
        assertEquals(
                ConnectionStates.ONLINE,
                ConnectionStates.derive("ACTIVE", NOW.minusSeconds(120), NOW, STALE, OFFLINE));
        assertEquals(
                ConnectionStates.STALE,
                ConnectionStates.derive("ACTIVE", NOW.minusSeconds(121), NOW, STALE, OFFLINE));
        assertEquals(
                ConnectionStates.STALE,
                ConnectionStates.derive("ACTIVE", NOW.minusSeconds(300), NOW, STALE, OFFLINE));
        assertEquals(
                ConnectionStates.OFFLINE,
                ConnectionStates.derive("ACTIVE", NOW.minusSeconds(301), NOW, STALE, OFFLINE));
        assertEquals(ConnectionStates.NEVER, ConnectionStates.derive("ACTIVE", null, NOW, STALE, OFFLINE));
    }

    @Test
    void futureContactIsTreatedAsOnline() {
        assertEquals(
                ConnectionStates.ONLINE,
                ConnectionStates.derive("ACTIVE", NOW.plusSeconds(30), NOW, STALE, OFFLINE));
    }

    @Test
    void parseIsCaseInsensitiveAndRejectsUnknown() {
        assertEquals(ConnectionStates.STALE, ConnectionStates.parse(" stale "));
        assertNull(ConnectionStates.parse("bogus"));
        assertNull(ConnectionStates.parse(""));
        assertTrue(ConnectionStates.isValid(null));
        assertTrue(ConnectionStates.isValid("online"));
        assertFalse(ConnectionStates.isValid("bogus"));
    }
}
