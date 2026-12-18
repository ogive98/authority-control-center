package com.authority.cc.registry.domain;

import java.util.List;
import java.util.Locale;

/** Cycle de vie gouverné d'un composant (qualification opérateur, sans effet sur le Runtime). */
public final class ComponentGovernance {

    public static final List<String> LIFECYCLES = List.of("SUPPORTED", "DEPRECATED", "RETIRED");
    public static final int MAX_NOTE = 500;

    private ComponentGovernance() {}

    public static String requireKey(String raw) {
        String key = raw == null ? "" : raw.trim();
        if (!RegistryPayloads.KEY_PATTERN.matcher(key).matches()) {
            throw new IllegalArgumentException("Component key must match ^[a-z][a-z0-9_.-]{0,39}$");
        }
        return key;
    }

    public static String normalizeLifecycle(String raw) {
        String lifecycle = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
        if (!LIFECYCLES.contains(lifecycle)) {
            throw new IllegalArgumentException("lifecycle must be SUPPORTED, DEPRECATED or RETIRED");
        }
        return lifecycle;
    }

    public static String normalizeNote(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String note = raw.trim();
        if (note.length() > MAX_NOTE) {
            throw new IllegalArgumentException("note must be at most 500 characters");
        }
        return note;
    }
}
