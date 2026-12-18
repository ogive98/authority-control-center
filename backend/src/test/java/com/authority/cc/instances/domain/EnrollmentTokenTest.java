package com.authority.cc.instances.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EnrollmentTokenTest {

    private static final Instant NOW = Instant.parse("2026-12-18T10:00:00Z");

    private static EnrollmentToken token(String status, Instant expiresAt) {
        return new EnrollmentToken(UUID.randomUUID(), UUID.randomUUID(), status, expiresAt, NOW.minusSeconds(60), null, null);
    }

    @Test
    void activeTokenPastExpiryReportsExpired() {
        assertEquals("EXPIRED", token("ACTIVE", NOW).effectiveStatus(NOW));
        assertEquals("ACTIVE", token("ACTIVE", NOW.plusSeconds(1)).effectiveStatus(NOW));
    }

    @Test
    void terminalStatusesAreUnchanged() {
        assertEquals("USED", token("USED", NOW.minusSeconds(10)).effectiveStatus(NOW));
        assertEquals("REVOKED", token("REVOKED", NOW.minusSeconds(10)).effectiveStatus(NOW));
    }
}
