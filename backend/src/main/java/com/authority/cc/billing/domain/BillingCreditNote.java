package com.authority.cc.billing.domain;

import java.time.Instant;
import java.util.UUID;

public record BillingCreditNote(
        UUID id,
        String number,
        UUID invoiceId,
        UUID customerId,
        String editionCode,
        String currency,
        long subtotalMinor,
        int taxRateBp,
        long taxMinor,
        long totalMinor,
        String reason,
        Instant issuedAt,
        UUID issuedBy) {}
