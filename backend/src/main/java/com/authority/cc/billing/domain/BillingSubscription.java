package com.authority.cc.billing.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record BillingSubscription(
        UUID id,
        UUID customerId,
        UUID planId,
        String editionCode,
        int quantity,
        String status,
        LocalDate startsOn,
        LocalDate endsOn,
        Instant createdAt,
        UUID createdBy,
        Instant endedAt,
        String endedReason) {

    public boolean isActive() {
        return "ACTIVE".equals(status);
    }
}
