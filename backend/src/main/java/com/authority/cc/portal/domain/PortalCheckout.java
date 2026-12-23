package com.authority.cc.portal.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record PortalCheckout(
        UUID id,
        UUID accountId,
        UUID customerId,
        UUID planId,
        String planCode,
        String planName,
        String editionCode,
        String instanceName,
        String currency,
        String interval,
        long unitAmountMinor,
        int taxRateBp,
        int quantity,
        long subtotalMinor,
        long taxMinor,
        long totalMinor,
        LocalDate periodStart,
        LocalDate periodEnd,
        String status,
        String provider,
        String providerSessionId,
        String paymentUrl,
        String paymentReference,
        UUID subscriptionId,
        UUID invoiceId,
        UUID instanceId,
        UUID licenseId,
        Instant createdAt,
        Instant updatedAt,
        Instant completedAt,
        Instant cancelledAt) {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_COMPLETED = "COMPLETED";
    public static final String STATUS_CANCELLED = "CANCELLED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String PROVIDER_STRIPE = "STRIPE";
    public static final String PROVIDER_MANUAL = "MANUAL";

    public boolean isPending() {
        return STATUS_PENDING.equals(status);
    }

    public boolean isCompleted() {
        return STATUS_COMPLETED.equals(status);
    }
}
