package com.authority.cc.licensing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class LicenseStateTest {

    private static final Instant EXPIRES = Instant.parse("2027-01-01T00:00:00Z");

    @Test
    void noneWithoutLicense() {
        assertEquals(
                LicenseState.NONE,
                LicenseState.derive(false, false, EXPIRES, 10, Instant.parse("2026-12-17T00:00:00Z")));
    }

    @Test
    void revokedEvenWhenNotExpired() {
        assertEquals(
                LicenseState.REVOKED,
                LicenseState.derive(true, true, EXPIRES, 10, Instant.parse("2026-12-17T00:00:00Z")));
        assertFalse(LicenseState.REVOKED.servesDocument());
    }

    @Test
    void activeUpToExpiryInclusive() {
        assertEquals(LicenseState.ACTIVE, LicenseState.derive(true, false, EXPIRES, 10, EXPIRES));
        assertTrue(LicenseState.ACTIVE.servesDocument());
    }

    @Test
    void graceBetweenExpiryAndGraceEnd() {
        assertEquals(
                LicenseState.GRACE,
                LicenseState.derive(true, false, EXPIRES, 10, EXPIRES.plusSeconds(5 * 24 * 3600L)));
        assertEquals(
                LicenseState.EXPIRED,
                LicenseState.derive(true, false, EXPIRES, 10, EXPIRES.plusSeconds(10 * 24 * 3600L + 1)));
    }

    @Test
    void zeroGraceExpiresImmediatelyAfterExpiry() {
        assertEquals(
                LicenseState.EXPIRED,
                LicenseState.derive(true, false, EXPIRES, 0, EXPIRES.plusSeconds(1)));
    }
}
