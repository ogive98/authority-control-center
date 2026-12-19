package com.authority.cc.billing.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.regex.Pattern;

/** Calculs monétaires en unités mineures (entiers), arrondis HALF_UP, sans flottant. */
public final class BillingMath {

    public static final Pattern CURRENCY_PATTERN = Pattern.compile("^[A-Z]{3}$");
    public static final Pattern PLAN_CODE_PATTERN = Pattern.compile("^[a-z][a-z0-9-]{1,39}$");
    public static final int MAX_TAX_RATE_BP = 3000;
    public static final long MAX_UNIT_AMOUNT_MINOR = 100_000_000_000L;

    private BillingMath() {}

    public static String normalizeCurrency(String raw) {
        return raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
    }

    public static boolean isValidCurrency(String currency) {
        return currency != null && CURRENCY_PATTERN.matcher(currency).matches();
    }

    public static String normalizePlanCode(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }

    public static boolean isValidPlanCode(String code) {
        return code != null && PLAN_CODE_PATTERN.matcher(code).matches();
    }

    public static long subtotalMinor(long unitAmountMinor, int quantity) {
        if (unitAmountMinor < 0) {
            throw new IllegalArgumentException("unitAmountMinor must be >= 0");
        }
        if (quantity < 1) {
            throw new IllegalArgumentException("quantity must be >= 1");
        }
        return Math.multiplyExact(unitAmountMinor, (long) quantity);
    }

    public static long taxMinor(long subtotalMinor, int taxRateBp) {
        if (subtotalMinor < 0) {
            throw new IllegalArgumentException("subtotalMinor must be >= 0");
        }
        if (taxRateBp < 0 || taxRateBp > MAX_TAX_RATE_BP) {
            throw new IllegalArgumentException("taxRateBp out of range");
        }
        return BigDecimal.valueOf(subtotalMinor)
                .multiply(BigDecimal.valueOf(taxRateBp))
                .divide(BigDecimal.valueOf(10_000), 0, RoundingMode.HALF_UP)
                .longValueExact();
    }

    public static long totalMinor(long subtotalMinor, int taxRateBp) {
        return Math.addExact(subtotalMinor, taxMinor(subtotalMinor, taxRateBp));
    }

    /** Revenu mensuel normalisé d'un abonnement : annuel divisé par 12, arrondi au centime. */
    public static long monthlyMinor(long unitAmountMinor, int quantity, BillingInterval interval) {
        long subtotal = subtotalMinor(unitAmountMinor, quantity);
        if (interval == BillingInterval.MONTHLY) {
            return subtotal;
        }
        return BigDecimal.valueOf(subtotal)
                .divide(BigDecimal.valueOf(12), 0, RoundingMode.HALF_UP)
                .longValueExact();
    }

    public static long annualMinor(long monthlyMinor) {
        if (monthlyMinor < 0) {
            throw new IllegalArgumentException("monthlyMinor must be >= 0");
        }
        return Math.multiplyExact(monthlyMinor, 12L);
    }

    /** Taux d'encaissement en pourcentage arrondi à 0,1 ; null si rien n'est facturé. */
    public static Double collectionRatePercent(long paidMinor, long invoicedMinor) {
        if (invoicedMinor <= 0 || paidMinor < 0) {
            return null;
        }
        return BigDecimal.valueOf(paidMinor)
                .multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(invoicedMinor), 1, RoundingMode.HALF_UP)
                .doubleValue();
    }
}
