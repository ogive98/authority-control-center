package com.authority.cc.licensing.domain;

import java.time.Duration;
import java.time.Instant;

public enum LicenseState {
    ACTIVE,
    GRACE,
    EXPIRED,
    REVOKED,
    NONE;

    public static LicenseState derive(
            boolean hasLicense, boolean revoked, Instant expiresAt, int graceDays, Instant now) {
        if (!hasLicense) {
            return NONE;
        }
        if (revoked) {
            return REVOKED;
        }
        if (!now.isAfter(expiresAt)) {
            return ACTIVE;
        }
        Instant graceEnd = expiresAt.plus(Duration.ofDays(graceDays));
        return now.isAfter(graceEnd) ? EXPIRED : GRACE;
    }

    public boolean servesDocument() {
        return this == ACTIVE || this == GRACE || this == EXPIRED;
    }
}
