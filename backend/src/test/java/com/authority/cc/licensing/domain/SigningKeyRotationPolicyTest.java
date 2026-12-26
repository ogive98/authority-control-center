package com.authority.cc.licensing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.authority.cc.licensing.domain.SigningKeyRotationPolicy.ExpiryState;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class SigningKeyRotationPolicyTest {

    private static final Instant CREATED = Instant.parse("2026-12-01T00:00:00Z");
    private static final Duration MAX_AGE = Duration.ofDays(90);
    private static final Duration WARNING = Duration.ofDays(14);

    @Test
    void youngKeyIsOk() {
        assertEquals(
                ExpiryState.OK,
                SigningKeyRotationPolicy.expiryState(CREATED, CREATED.plus(Duration.ofDays(10)), MAX_AGE, WARNING));
    }

    @Test
    void keyJustBeforeWarningWindowIsOk() {
        assertEquals(
                ExpiryState.OK,
                SigningKeyRotationPolicy.expiryState(
                        CREATED, CREATED.plus(MAX_AGE).minus(WARNING).minusSeconds(1), MAX_AGE, WARNING));
    }

    @Test
    void keyAtWarningWindowBoundaryIsExpiring() {
        assertEquals(
                ExpiryState.EXPIRING,
                SigningKeyRotationPolicy.expiryState(CREATED, CREATED.plus(MAX_AGE).minus(WARNING), MAX_AGE, WARNING));
    }

    @Test
    void keyJustBeforeExpiryIsExpiring() {
        assertEquals(
                ExpiryState.EXPIRING,
                SigningKeyRotationPolicy.expiryState(CREATED, CREATED.plus(MAX_AGE).minusSeconds(1), MAX_AGE, WARNING));
    }

    @Test
    void keyAtExpiryBoundaryIsExpired() {
        assertEquals(
                ExpiryState.EXPIRED,
                SigningKeyRotationPolicy.expiryState(CREATED, CREATED.plus(MAX_AGE), MAX_AGE, WARNING));
    }

    @Test
    void keyAfterExpiryIsExpired() {
        assertEquals(
                ExpiryState.EXPIRED,
                SigningKeyRotationPolicy.expiryState(CREATED, CREATED.plus(MAX_AGE).plusSeconds(1), MAX_AGE, WARNING));
    }

    @Test
    void overlapIsActiveStrictlyBeforeEnd() {
        Instant end = CREATED.plus(Duration.ofDays(7));
        assertTrue(SigningKeyRotationPolicy.overlapActive(end, end.minusSeconds(1)));
        assertFalse(SigningKeyRotationPolicy.overlapActive(end, end));
        assertFalse(SigningKeyRotationPolicy.overlapActive(end, end.plusSeconds(1)));
        assertFalse(SigningKeyRotationPolicy.overlapActive(null, CREATED));
    }
}