package com.authority.cc.billing.domain;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Locale;

/** Règles multi-devises (L27, CC-ADR-037) — cohérence même devise, période d'export bornée. */
public final class MultiCurrencyRules {

    public static final int MAX_EXPORT_RANGE_DAYS = 366;

    private MultiCurrencyRules() {}

    public static void requireSameCurrency(String invoiceCurrency, String operationCurrency, String label) {
        String prefix = label == null || label.isBlank() ? "Operation" : label;
        if (invoiceCurrency == null
                || operationCurrency == null
                || !invoiceCurrency.equals(operationCurrency)) {
            throw new IllegalArgumentException(prefix + " currency must match invoice currency");
        }
    }

    public static String normalizeOptionalCurrency(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String currency = raw.trim().toUpperCase(Locale.ROOT);
        if (!BillingMath.isValidCurrency(currency)) {
            throw new IllegalArgumentException("Invalid currency filter");
        }
        return currency;
    }

    public static void validateExportRange(LocalDate from, LocalDate to) {
        if (from == null || to == null) {
            throw new IllegalArgumentException("from and to are required");
        }
        if (from.isAfter(to)) {
            throw new IllegalArgumentException("from must not be after to");
        }
        if (ChronoUnit.DAYS.between(from, to) > MAX_EXPORT_RANGE_DAYS) {
            throw new IllegalArgumentException("Export range cannot exceed " + MAX_EXPORT_RANGE_DAYS + " days");
        }
    }
}
