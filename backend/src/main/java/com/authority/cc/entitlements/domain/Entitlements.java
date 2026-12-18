package com.authority.cc.entitlements.domain;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** Normalisation et validation des capacités d'une affectation d'entitlement. */
public final class Entitlements {

    public static final Pattern KEY_PATTERN = Pattern.compile("^[a-z][a-z0-9_.-]{0,39}$");
    public static final int MAX_KEYS = 50;
    public static final long MAX_LIMIT_VALUE = 1_000_000_000L;

    private Entitlements() {}

    public static List<String> normalizeModules(List<String> raw) {
        if (raw == null) {
            return List.of();
        }
        if (raw.size() > MAX_KEYS) {
            throw new IllegalArgumentException("Too many modules (max " + MAX_KEYS + ")");
        }
        TreeSet<String> unique = new TreeSet<>();
        for (String module : raw) {
            if (module == null || module.isBlank()) {
                throw new IllegalArgumentException("Module key is required");
            }
            String key = module.trim().toLowerCase(Locale.ROOT);
            if (!KEY_PATTERN.matcher(key).matches()) {
                throw new IllegalArgumentException("Invalid module key: " + module);
            }
            unique.add(key);
        }
        return List.copyOf(unique);
    }

    public static Map<String, Long> normalizeLimits(Map<String, Long> raw) {
        if (raw == null) {
            return Map.of();
        }
        if (raw.size() > MAX_KEYS) {
            throw new IllegalArgumentException("Too many limits (max " + MAX_KEYS + ")");
        }
        TreeMap<String, Long> sorted = new TreeMap<>();
        for (Map.Entry<String, Long> entry : raw.entrySet()) {
            String rawKey = entry.getKey();
            if (rawKey == null || rawKey.isBlank()) {
                throw new IllegalArgumentException("Limit key is required");
            }
            String key = rawKey.trim().toLowerCase(Locale.ROOT);
            if (!KEY_PATTERN.matcher(key).matches()) {
                throw new IllegalArgumentException("Invalid limit key: " + rawKey);
            }
            Long value = entry.getValue();
            if (value == null || value < 0 || value > MAX_LIMIT_VALUE) {
                throw new IllegalArgumentException("Invalid limit value for " + key);
            }
            sorted.put(key, value);
        }
        return Collections.unmodifiableMap(sorted);
    }
}
