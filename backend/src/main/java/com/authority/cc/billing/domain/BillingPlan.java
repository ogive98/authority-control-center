package com.authority.cc.billing.domain;

import java.time.Instant;
import java.util.UUID;

public record BillingPlan(
        UUID id,
        String code,
        String name,
        String editionCode,
        String currency,
        BillingInterval interval,
        long unitAmountMinor,
        int taxRateBp,
        String status,
        Instant createdAt,
        UUID createdBy,
        Instant retiredAt,
        String retiredReason) {

    public boolean isActive() {
        return "ACTIVE".equals(status);
    }
}
