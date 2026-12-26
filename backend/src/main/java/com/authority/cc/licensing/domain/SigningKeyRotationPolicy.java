package com.authority.cc.licensing.domain;

import java.time.Duration;
import java.time.Instant;

/** Politique d'expiration et de chevauchement des clés de signature (L19, CC-ADR-029) — logique pure. */
public final class SigningKeyRotationPolicy {

    public enum ExpiryState {
        OK,
        EXPIRING,
        EXPIRED
    }

    private SigningKeyRotationPolicy() {}

    public static ExpiryState expiryState(
            Instant createdAt, Instant now, Duration maxAge, Duration warningWindow) {
        Instant expiresAt = createdAt.plus(maxAge);
        if (!now.isBefore(expiresAt)) {
            return ExpiryState.EXPIRED;
        }
        if (!now.isBefore(expiresAt.minus(warningWindow))) {
            return ExpiryState.EXPIRING;
        }
        return ExpiryState.OK;
    }

    public static boolean overlapActive(Instant overlapUntil, Instant now) {
        return overlapUntil != null && overlapUntil.isAfter(now);
    }
}