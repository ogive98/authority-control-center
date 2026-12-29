package com.authority.cc.billing.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.regex.Pattern;

/** Règles TVA et CGV (L27, CC-ADR-037) — calcul au centime, mention et version obligatoires. */
public final class VatRules {

    public static final Pattern CGV_VERSION_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,19}$");

    private VatRules() {}

    public static String normalizeCgvVersion(String raw) {
        return raw == null ? "" : raw.trim();
    }

    public static boolean isValidCgvVersion(String version) {
        return version != null && CGV_VERSION_PATTERN.matcher(version).matches();
    }

    public static String requireCgvVersion(String raw) {
        String version = normalizeCgvVersion(raw);
        if (!isValidCgvVersion(version)) {
            throw new IllegalArgumentException("CGV version is required and must match " + CGV_VERSION_PATTERN.pattern());
        }
        return version;
    }

    public static String taxRatePercentLabel(int taxRateBp) {
        if (taxRateBp < 0 || taxRateBp > BillingMath.MAX_TAX_RATE_BP) {
            throw new IllegalArgumentException("taxRateBp out of range");
        }
        BigDecimal percent = BigDecimal.valueOf(taxRateBp)
                .divide(BigDecimal.valueOf(100), 2, RoundingMode.UNNECESSARY)
                .stripTrailingZeros();
        return percent.toPlainString() + " %";
    }

    public static String vatMention(int taxRateBp, long taxMinor, String currency) {
        if (taxMinor < 0) {
            throw new IllegalArgumentException("taxMinor must be >= 0");
        }
        if (!BillingMath.isValidCurrency(currency)) {
            throw new IllegalArgumentException("Invalid currency");
        }
        String amount = BigDecimal.valueOf(taxMinor, 2).toPlainString();
        return "TVA " + taxRatePercentLabel(taxRateBp) + " : " + amount + " " + currency;
    }
}
