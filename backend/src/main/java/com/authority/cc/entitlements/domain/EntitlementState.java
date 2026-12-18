package com.authority.cc.entitlements.domain;

import java.time.Instant;

public enum EntitlementState {
    ACTIVE,
    SCHEDULED,
    EXPIRED,
    REVOKED,
    NONE;

    public static EntitlementState derive(
            boolean present, boolean revoked, Instant effectiveFrom, Instant expiresAt, Instant now) {
        if (!present) {
            return NONE;
        }
        if (revoked) {
            return REVOKED;
        }
        if (now.isBefore(effectiveFrom)) {
            return SCHEDULED;
        }
        if (!now.isBefore(expiresAt)) {
            return EXPIRED;
        }
        return ACTIVE;
    }

    public boolean servesDocument() {
        return this == ACTIVE;
    }
}
