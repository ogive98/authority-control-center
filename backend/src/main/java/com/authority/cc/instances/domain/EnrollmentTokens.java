package com.authority.cc.instances.domain;

import com.authority.cc.shared.crypto.Hashing;
import java.security.SecureRandom;
import java.util.Locale;

/** Jetons d'enrôlement à usage unique : format CCENR-XXXX-XXXX-XXXX, seul le SHA-256 est stocké. */
public final class EnrollmentTokens {

    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int GROUPS = 3;
    private static final int GROUP_LENGTH = 4;

    private EnrollmentTokens() {}

    public static String generate() {
        StringBuilder out = new StringBuilder("CCENR");
        for (int g = 0; g < GROUPS; g++) {
            out.append('-');
            for (int i = 0; i < GROUP_LENGTH; i++) {
                out.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
            }
        }
        return out.toString();
    }

    public static String normalize(String raw) {
        return raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
    }

    public static String hash(String raw) {
        return Hashing.sha256Hex(normalize(raw));
    }

    public static boolean isWellFormed(String raw) {
        return normalize(raw).matches("^CCENR(-[A-Z0-9]{4}){3}$");
    }
}
