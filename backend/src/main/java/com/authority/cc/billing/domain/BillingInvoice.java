package com.authority.cc.billing.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record BillingInvoice(
        UUID id,
        String number,
        UUID subscriptionId,
        UUID customerId,
        String editionCode,
        String planCode,
        String planName,
        String currency,
        BillingInterval interval,
        long unitAmountMinor,
        int quantity,
        long subtotalMinor,
        int taxRateBp,
        long taxMinor,
        long totalMinor,
        LocalDate periodStart,
        LocalDate periodEnd,
        InvoiceStatus status,
        LocalDate dueDate,
        Instant issuedAt,
        Instant paidAt,
        Instant createdAt,
        UUID createdBy,
        Instant voidedAt,
        String voidedReason) {

    public long balanceMinor(long paidMinor) {
        return Math.max(0, totalMinor - Math.max(0, paidMinor));
    }

    public boolean overdueOn(LocalDate today, long paidMinor) {
        return status == InvoiceStatus.ISSUED
                && dueDate != null
                && dueDate.isBefore(today)
                && balanceMinor(paidMinor) > 0;
    }
}
