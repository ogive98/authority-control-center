package com.authority.cc.entitlements.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class EntitlementStateTest {

    private static final Instant FROM = Instant.parse("2026-12-18T10:00:00Z");
    private static final Instant TO = Instant.parse("2027-12-18T10:00:00Z");

    @Test
    void derivesStates() {
        assertEquals(EntitlementState.NONE, EntitlementState.derive(false, false, FROM, TO, FROM));
        assertEquals(EntitlementState.REVOKED, EntitlementState.derive(true, true, FROM, TO, FROM));
        assertEquals(
                EntitlementState.SCHEDULED,
                EntitlementState.derive(true, false, FROM, TO, FROM.minusSeconds(1)));
        assertEquals(EntitlementState.ACTIVE, EntitlementState.derive(true, false, FROM, TO, FROM));
        assertEquals(
                EntitlementState.ACTIVE,
                EntitlementState.derive(true, false, FROM, TO, TO.minusSeconds(1)));
        assertEquals(EntitlementState.EXPIRED, EntitlementState.derive(true, false, FROM, TO, TO));
    }

    @Test
    void onlyActiveStateServesDocument() {
        assertTrue(EntitlementState.ACTIVE.servesDocument());
        assertFalse(EntitlementState.SCHEDULED.servesDocument());
        assertFalse(EntitlementState.EXPIRED.servesDocument());
        assertFalse(EntitlementState.REVOKED.servesDocument());
        assertFalse(EntitlementState.NONE.servesDocument());
    }
}
