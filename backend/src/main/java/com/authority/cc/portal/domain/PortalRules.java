package com.authority.cc.portal.domain;

import java.time.LocalDate;
import java.util.Locale;
import java.util.regex.Pattern;

public final class PortalRules {

    private static final Pattern EMAIL = Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");
    private static final Pattern CHECKOUT_STATUSES =
            Pattern.compile("^(PENDING|COMPLETED|CANCELLED|FAILED)$");

    private PortalRules() {}

    public static String normalizeEmail(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }

    public static boolean isValidEmail(String email) {
        return email != null && email.length() <= 254 && EMAIL.matcher(email).matches();
    }

    public static boolean isValidPassword(String password) {
        return password != null && password.length() >= 12 && password.length() <= 200;
    }

    public static String requireText(String raw, int max, String label) {
        String value = raw == null ? "" : raw.trim();
        if (value.length() < 2 || value.length() > max) {
            throw new IllegalArgumentException(label + " must contain 2 to " + max + " characters");
        }
        return value;
    }

    public static String normalizeCheckoutStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String status = raw.trim().toUpperCase(Locale.ROOT);
        if (!CHECKOUT_STATUSES.matcher(status).matches()) {
            throw new IllegalArgumentException("Unknown checkout status");
        }
        return status;
    }

    public static LocalDate periodEnd(LocalDate start, String interval) {
        if ("MONTHLY".equals(interval)) {
            return start.plusMonths(1);
        }
        if ("YEARLY".equals(interval)) {
            return start.plusYears(1);
        }
        throw new IllegalArgumentException("Unknown billing interval");
    }
}
