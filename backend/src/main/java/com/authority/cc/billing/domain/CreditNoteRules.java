package com.authority.cc.billing.domain;

/** Règles d'avoir (L27, CC-ADR-037) — plafond cumulé paiements + avoirs, statuts autorisés. */
public final class CreditNoteRules {

    private CreditNoteRules() {}

    public static boolean canIssue(InvoiceStatus status) {
        return status == InvoiceStatus.ISSUED;
    }

    public static long remainingMinor(long totalMinor, long paidMinor, long creditedMinor) {
        if (totalMinor < 0 || paidMinor < 0 || creditedMinor < 0) {
            throw new IllegalArgumentException("Amounts must be >= 0");
        }
        return Math.max(0, totalMinor - paidMinor - creditedMinor);
    }

    public static CreditAmounts compute(long requestedSubtotalMinor, int taxRateBp, long remainingMinor) {
        if (requestedSubtotalMinor <= 0) {
            throw new IllegalArgumentException("Credit note subtotal must be > 0");
        }
        if (remainingMinor < 0) {
            throw new IllegalArgumentException("Remaining balance must be >= 0");
        }
        long tax = BillingMath.taxMinor(requestedSubtotalMinor, taxRateBp);
        long total = Math.addExact(requestedSubtotalMinor, tax);
        if (total > remainingMinor) {
            throw new IllegalArgumentException("Credit note exceeds remaining invoice balance");
        }
        return new CreditAmounts(requestedSubtotalMinor, taxRateBp, tax, total);
    }

    public static String numberPrefix(int year) {
        return "AV-" + year + "-";
    }

    public static String formatNumber(int year, int sequence) {
        if (sequence < 1) {
            throw new IllegalArgumentException("sequence must be >= 1");
        }
        return numberPrefix(year) + String.format(java.util.Locale.ROOT, "%06d", sequence);
    }

    public record CreditAmounts(long subtotalMinor, int taxRateBp, long taxMinor, long totalMinor) {}
}
