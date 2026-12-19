package com.authority.cc.billing.domain;

import java.util.Locale;

public enum InvoiceStatus {
    DRAFT,
    ISSUED,
    PAID,
    VOID;

    public static InvoiceStatus parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "DRAFT" -> DRAFT;
            case "ISSUED" -> ISSUED;
            case "PAID" -> PAID;
            case "VOID" -> VOID;
            default -> null;
        };
    }
}
