package com.authority.cc.shared.crypto;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class RecoveryCodes {

    public static final int BATCH_SIZE = 3;
    public static final int LENGTH = 10;
    private static final char[] ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    private RecoveryCodes() {}

    public static List<String> generateBatch() {
        List<String> codes = new ArrayList<>(BATCH_SIZE);
        for (int i = 0; i < BATCH_SIZE; i++) {
            codes.add(generateOne());
        }
        return List.copyOf(codes);
    }

    static String generateOne() {
        char[] chars = new char[LENGTH];
        for (int i = 0; i < LENGTH; i++) {
            chars[i] = ALPHABET[RANDOM.nextInt(ALPHABET.length)];
        }
        String raw = new String(chars);
        return raw.substring(0, 5) + "-" + raw.substring(5);
    }

    public static String normalize(String input) {
        if (input == null) {
            return "";
        }
        return input.replace("-", "")
                .replace(" ", "")
                .replace("\t", "")
                .trim()
                .toUpperCase(Locale.ROOT);
    }

    public static boolean isWellFormed(String normalized) {
        return normalized != null && normalized.matches("[A-Z2-9]{10}");
    }
}
