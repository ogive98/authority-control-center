package com.authority.cc.billing.domain;

import java.util.Locale;

public enum BillingInterval {
    MONTHLY,
    YEARLY;

    public static BillingInterval parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "MONTHLY" -> MONTHLY;
            case "YEARLY" -> YEARLY;
            default -> null;
        };
    }
}
