package com.authority.cc.editions.domain;

import java.util.Locale;

/** Codes d'édition : minuscules, chiffres et tirets (ex. standard, standalone, hybrid, pro, classic). */
public final class EditionCodes {

    private static final String PATTERN = "^[a-z][a-z0-9-]{1,29}$";

    private EditionCodes() {}

    public static String normalize(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }

    public static boolean isValid(String code) {
        return code != null && code.matches(PATTERN);
    }
}
