package com.authority.cc.billing.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record BillingPayment(
        UUID id,
        UUID invoiceId,
        long amountMinor,
        String currency,
        String method,
        String reference,
        LocalDate receivedOn,
        String note,
        Instant recordedAt,
        UUID recordedBy) {}
