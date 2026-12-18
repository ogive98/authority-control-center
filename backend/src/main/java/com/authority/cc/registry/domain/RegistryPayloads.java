package com.authority.cc.registry.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Validation stricte de la déclaration registry envoyée par l'agent (schéma fermé, borné). */
public final class RegistryPayloads {

    public static final Pattern KEY_PATTERN = Pattern.compile("^[a-z][a-z0-9_.-]{0,39}$");
    public static final Pattern VERSION_PATTERN =
            Pattern.compile("^[0-9]{1,6}\\.[0-9]{1,6}\\.[0-9]{1,6}(?:-[0-9A-Za-z][0-9A-Za-z.-]{0,23})?$");
    public static final int MAX_COMPONENTS = 100;
    public static final int MAX_VERSION = 40;
    private static final Set<String> ALLOWED_KEYS = Set.of("collectedAt", "components");
    private static final Set<String> COMPONENT_KEYS = Set.of("key", "version");

    private RegistryPayloads() {}

    public record Declaration(Instant collectedAt, List<Component> components) {}

    public record Component(String key, String version) {}

    public static Declaration validate(Map<String, Object> raw, Instant now, Duration clockSkew) {
        if (raw == null) {
            throw new IllegalArgumentException("Registry body is required");
        }
        for (String key : raw.keySet()) {
            if (!ALLOWED_KEYS.contains(key)) {
                throw new IllegalArgumentException("Unknown registry field: " + key);
            }
        }
        Object collectedRaw = raw.get("collectedAt");
        if (!(collectedRaw instanceof String collectedText)) {
            throw new IllegalArgumentException("collectedAt is required (ISO-8601 instant)");
        }
        Instant collectedAt;
        try {
            collectedAt = Instant.parse(collectedText);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("collectedAt must be an ISO-8601 instant");
        }
        long skewMs = Math.abs(Duration.between(collectedAt, now).toMillis());
        if (skewMs > clockSkew.toMillis()) {
            throw new IllegalArgumentException("collectedAt outside allowed clock skew window");
        }
        return new Declaration(collectedAt, normalizeComponents(raw.get("components")));
    }

    private static List<Component> normalizeComponents(Object raw) {
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("components is required and must be an array");
        }
        if (list.isEmpty() || list.size() > MAX_COMPONENTS) {
            throw new IllegalArgumentException("components must contain between 1 and 100 entries");
        }
        Set<String> seen = new LinkedHashSet<>();
        List<Component> out = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> entry)) {
                throw new IllegalArgumentException("Each component must be an object");
            }
            for (Object key : entry.keySet()) {
                if (!(key instanceof String k) || !COMPONENT_KEYS.contains(k)) {
                    throw new IllegalArgumentException("Unknown component field: " + key);
                }
            }
            Object keyRaw = entry.get("key");
            if (!(keyRaw instanceof String key) || !KEY_PATTERN.matcher(key).matches()) {
                throw new IllegalArgumentException("Component key must match ^[a-z][a-z0-9_.-]{0,39}$");
            }
            if (!seen.add(key)) {
                throw new IllegalArgumentException("Duplicate component key: " + key);
            }
            Object versionRaw = entry.get("version");
            if (!(versionRaw instanceof String version)
                    || version.length() > MAX_VERSION
                    || !VERSION_PATTERN.matcher(version).matches()) {
                throw new IllegalArgumentException(
                        "Component version must be semver (ex. 1.2.3) of at most 40 characters");
            }
            out.add(new Component(key, version));
        }
        out.sort((a, b) -> a.key().compareTo(b.key()));
        return out;
    }
}
