package com.authority.cc.billing.domain;

import java.time.Instant;
import java.util.UUID;

public record BillingReminder(
        UUID id,
        UUID invoiceId,
        int level,
        String triggerType,
        String reason,
        Instant createdAt,
        UUID createdBy) {}
