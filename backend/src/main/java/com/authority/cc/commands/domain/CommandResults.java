package com.authority.cc.commands.domain;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Validation stricte du résultat renvoyé par l'agent pour une commande (schéma fermé, borné). */
public final class CommandResults {

    public static final String SUCCEEDED = "SUCCEEDED";
    public static final String FAILED = "FAILED";
    public static final int MAX_SUMMARY = 500;
    public static final int MAX_DATA_ENTRIES = 30;
    public static final int MAX_DATA_STRING = 200;
    private static final Pattern KEY_PATTERN = Pattern.compile("^[a-z][a-z0-9_.-]{0,39}$");
    private static final Set<String> ALLOWED_KEYS = Set.of("status", "summary", "data");
    private static final Set<String> STATUSES = Set.of(SUCCEEDED, FAILED);
    private static final double MAX_NUMBER_ABS = 1e15d;

    private CommandResults() {}

    public static Map<String, Object> normalize(Map<String, Object> raw) {
        if (raw == null) {
            throw new IllegalArgumentException("Result body is required");
        }
        for (String key : raw.keySet()) {
            if (!ALLOWED_KEYS.contains(key)) {
                throw new IllegalArgumentException("Unknown result field: " + key);
            }
        }
        Object statusRaw = raw.get("status");
        if (!(statusRaw instanceof String status) || !STATUSES.contains(status)) {
            throw new IllegalArgumentException("status must be SUCCEEDED or FAILED");
        }
        Map<String, Object> out = new TreeMap<>();
        out.put("status", status);
        Object summaryRaw = raw.get("summary");
        if (summaryRaw != null) {
            if (!(summaryRaw instanceof String summary) || summary.length() > MAX_SUMMARY) {
                throw new IllegalArgumentException("summary must be a string of at most 500 characters");
            }
            out.put("summary", summary);
        }
        Object dataRaw = raw.get("data");
        if (dataRaw != null) {
            out.put("data", normalizeData(dataRaw));
        }
        return Collections.unmodifiableMap(out);
    }

    private static Map<String, Object> normalizeData(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("data must be an object");
        }
        if (map.size() > MAX_DATA_ENTRIES) {
            throw new IllegalArgumentException("data must contain at most 30 entries");
        }
        Map<String, Object> out = new TreeMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String key) || !KEY_PATTERN.matcher(key).matches()) {
                throw new IllegalArgumentException("data key must match ^[a-z][a-z0-9_.-]{0,39}$");
            }
            Object value = entry.getValue();
            if (value instanceof String text) {
                if (text.length() > MAX_DATA_STRING) {
                    throw new IllegalArgumentException("data string values must be at most 200 characters");
                }
                out.put(key, text);
            } else if (value instanceof Boolean flag) {
                out.put(key, flag);
            } else if (value instanceof Number number) {
                out.put(key, boundedNumber(number));
            } else {
                throw new IllegalArgumentException("data values must be strings, booleans or numbers");
            }
        }
        return out;
    }

    private static Number boundedNumber(Number number) {
        if (number instanceof Integer || number instanceof Long || number instanceof Short || number instanceof Byte) {
            long value = number.longValue();
            if (Math.abs(value) > (long) MAX_NUMBER_ABS) {
                throw new IllegalArgumentException("data numeric value is out of range");
            }
            return value;
        }
        double value = number.doubleValue();
        if (Double.isNaN(value) || Double.isInfinite(value) || Math.abs(value) > MAX_NUMBER_ABS) {
            throw new IllegalArgumentException("data numeric value must be finite and within bounds");
        }
        return value;
    }
}
