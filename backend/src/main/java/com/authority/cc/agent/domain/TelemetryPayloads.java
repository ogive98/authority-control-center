package com.authority.cc.agent.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Validation stricte de la télémétrie passive envoyée par l'agent (schéma fermé, borné). */
public final class TelemetryPayloads {

    public static final List<String> HEALTH_VALUES = List.of("OK", "DEGRADED", "FAILING");
    public static final List<String> COMPONENT_STATUSES = List.of("UP", "DEGRADED", "DOWN");
    public static final Pattern KEY_PATTERN = Pattern.compile("^[a-z][a-z0-9_.-]{0,39}$");
    public static final int MAX_COMPONENTS = 50;
    public static final int MAX_METRICS = 50;
    public static final int MAX_MESSAGE = 200;
    public static final int MAX_VERSION = 64;
    private static final double MAX_METRIC_ABS = 1e15d;
    private static final long MAX_CLOCK_SKEW_MS = 86_400_000L;
    private static final Set<String> ALLOWED_KEYS =
            Set.of("appVersion", "health", "collectedAt", "components", "metrics", "clockSkewMs");
    private static final Set<String> COMPONENT_KEYS = Set.of("name", "status", "message");

    private TelemetryPayloads() {}

    public record Telemetry(
            String appVersion,
            String health,
            Instant collectedAt,
            List<Map<String, Object>> components,
            Map<String, Object> metrics,
            Long clockSkewMs) {}

    public static Telemetry validate(Map<String, Object> raw, Instant now, Duration clockSkew) {
        if (raw == null) {
            throw new IllegalArgumentException("Telemetry body is required");
        }
        for (String key : raw.keySet()) {
            if (!ALLOWED_KEYS.contains(key)) {
                throw new IllegalArgumentException("Unknown telemetry field: " + key);
            }
        }
        Object appVersionRaw = raw.get("appVersion");
        if (!(appVersionRaw instanceof String appVersionValue)
                || appVersionValue.isBlank()
                || appVersionValue.length() > MAX_VERSION) {
            throw new IllegalArgumentException("appVersion must be a non-blank string of at most 64 characters");
        }
        String appVersion = appVersionValue.trim();
        Object healthRaw = raw.get("health");
        if (!(healthRaw instanceof String health) || !HEALTH_VALUES.contains(health)) {
            throw new IllegalArgumentException("health must be OK, DEGRADED or FAILING");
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
        List<Map<String, Object>> components = normalizeComponents(raw.get("components"));
        Map<String, Object> metrics = normalizeMetrics(raw.get("metrics"));
        Long clockSkewMs = normalizeClockSkew(raw.get("clockSkewMs"));
        return new Telemetry(appVersion, health, collectedAt, components, metrics, clockSkewMs);
    }

    private static List<Map<String, Object>> normalizeComponents(Object raw) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("components must be an array");
        }
        if (list.size() > MAX_COMPONENTS) {
            throw new IllegalArgumentException("components must contain at most 50 entries");
        }
        Set<String> seen = new LinkedHashSet<>();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> entry)) {
                throw new IllegalArgumentException("Each component must be an object");
            }
            for (Object key : entry.keySet()) {
                if (!(key instanceof String k) || !COMPONENT_KEYS.contains(k)) {
                    throw new IllegalArgumentException("Unknown component field: " + key);
                }
            }
            Object nameRaw = entry.get("name");
            if (!(nameRaw instanceof String name) || !KEY_PATTERN.matcher(name).matches()) {
                throw new IllegalArgumentException("Component name must match ^[a-z][a-z0-9_.-]{0,39}$");
            }
            if (!seen.add(name)) {
                throw new IllegalArgumentException("Duplicate component name: " + name);
            }
            Object statusRaw = entry.get("status");
            if (!(statusRaw instanceof String status) || !COMPONENT_STATUSES.contains(status)) {
                throw new IllegalArgumentException("Component status must be UP, DEGRADED or DOWN");
            }
            Map<String, Object> normalized = new LinkedHashMap<>();
            normalized.put("name", name);
            normalized.put("status", status);
            Object messageRaw = entry.get("message");
            if (messageRaw != null) {
                if (!(messageRaw instanceof String message) || message.length() > MAX_MESSAGE) {
                    throw new IllegalArgumentException("Component message must be a string of at most 200 characters");
                }
                normalized.put("message", message);
            }
            out.add(normalized);
        }
        return out;
    }

    private static Map<String, Object> normalizeMetrics(Object raw) {
        if (raw == null) {
            return Map.of();
        }
        if (!(raw instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("metrics must be an object");
        }
        if (map.size() > MAX_METRICS) {
            throw new IllegalArgumentException("metrics must contain at most 50 entries");
        }
        Map<String, Object> out = new TreeMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String key) || !KEY_PATTERN.matcher(key).matches()) {
                throw new IllegalArgumentException("Metric key must match ^[a-z][a-z0-9_.-]{0,39}$");
            }
            Object value = entry.getValue();
            if (!(value instanceof Number number)) {
                throw new IllegalArgumentException("Metric value must be a number");
            }
            out.put(key, boundedNumber(number, "Metric value"));
        }
        return out;
    }

    private static Long normalizeClockSkew(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Integer || raw instanceof Long) {
            long value = ((Number) raw).longValue();
            if (Math.abs(value) > MAX_CLOCK_SKEW_MS) {
                throw new IllegalArgumentException("clockSkewMs is out of range");
            }
            return value;
        }
        throw new IllegalArgumentException("clockSkewMs must be an integer");
    }

    static Number boundedNumber(Number number, String label) {
        if (number instanceof Integer || number instanceof Long || number instanceof Short || number instanceof Byte) {
            long value = number.longValue();
            if (Math.abs(value) > (long) MAX_METRIC_ABS) {
                throw new IllegalArgumentException(label + " is out of range");
            }
            return value;
        }
        double value = number.doubleValue();
        if (Double.isNaN(value) || Double.isInfinite(value) || Math.abs(value) > MAX_METRIC_ABS) {
            throw new IllegalArgumentException(label + " must be a finite number within bounds");
        }
        return value;
    }
}
