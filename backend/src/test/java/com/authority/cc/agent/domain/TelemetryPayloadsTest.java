package com.authority.cc.agent.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TelemetryPayloadsTest {

    private static final Instant NOW = Instant.parse("2026-12-18T10:00:00Z");
    private static final Duration SKEW = Duration.ofMinutes(5);

    private static Map<String, Object> valid() {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("appVersion", "1.0.15-beta");
        raw.put("health", "OK");
        raw.put("collectedAt", NOW.minusSeconds(5).toString());
        raw.put(
                "components",
                List.of(
                        Map.of("name", "database", "status", "UP"),
                        Map.of("name", "licensing", "status", "DEGRADED", "message", "grace period")));
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("invoices.count", 42);
        metrics.put("latency.p95", 12.5);
        raw.put("metrics", metrics);
        raw.put("clockSkewMs", 8);
        return raw;
    }

    @Test
    void validatesAndNormalizesValidTelemetry() {
        TelemetryPayloads.Telemetry t = TelemetryPayloads.validate(valid(), NOW, SKEW);
        assertEquals("1.0.15-beta", t.appVersion());
        assertEquals("OK", t.health());
        assertEquals(NOW.minusSeconds(5), t.collectedAt());
        assertEquals(2, t.components().size());
        assertEquals("database", t.components().get(0).get("name"));
        assertEquals(42L, t.metrics().get("invoices.count"));
        assertEquals(12.5, t.metrics().get("latency.p95"));
        assertEquals(8L, t.clockSkewMs());
    }

    @Test
    void componentsAndMetricsAreOptional() {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("appVersion", "1.0");
        raw.put("health", "DEGRADED");
        raw.put("collectedAt", NOW.toString());
        TelemetryPayloads.Telemetry t = TelemetryPayloads.validate(raw, NOW, SKEW);
        assertTrue(t.components().isEmpty());
        assertTrue(t.metrics().isEmpty());
        assertNull(t.clockSkewMs());
    }

    @Test
    void rejectsUnknownTopLevelField() {
        Map<String, Object> raw = valid();
        raw.put("command", "rm -rf /");
        IllegalArgumentException ex =
                assertThrows(IllegalArgumentException.class, () -> TelemetryPayloads.validate(raw, NOW, SKEW));
        assertTrue(ex.getMessage().contains("Unknown telemetry field"));
    }

    @Test
    void rejectsStaleOrFutureCollectedAt() {
        Map<String, Object> old = valid();
        old.put("collectedAt", NOW.minus(Duration.ofMinutes(6)).toString());
        assertThrows(IllegalArgumentException.class, () -> TelemetryPayloads.validate(old, NOW, SKEW));
        Map<String, Object> future = valid();
        future.put("collectedAt", NOW.plus(Duration.ofMinutes(6)).toString());
        assertThrows(IllegalArgumentException.class, () -> TelemetryPayloads.validate(future, NOW, SKEW));
        Map<String, Object> malformed = valid();
        malformed.put("collectedAt", "yesterday");
        assertThrows(IllegalArgumentException.class, () -> TelemetryPayloads.validate(malformed, NOW, SKEW));
    }

    @Test
    void rejectsInvalidComponents() {
        Map<String, Object> badStatus = valid();
        badStatus.put("components", List.of(Map.of("name", "database", "status", "OK")));
        assertThrows(IllegalArgumentException.class, () -> TelemetryPayloads.validate(badStatus, NOW, SKEW));

        Map<String, Object> badName = valid();
        badName.put("components", List.of(Map.of("name", "Data Base", "status", "UP")));
        assertThrows(IllegalArgumentException.class, () -> TelemetryPayloads.validate(badName, NOW, SKEW));

        Map<String, Object> duplicate = valid();
        duplicate.put(
                "components",
                List.of(Map.of("name", "db", "status", "UP"), Map.of("name", "db", "status", "DOWN")));
        assertThrows(IllegalArgumentException.class, () -> TelemetryPayloads.validate(duplicate, NOW, SKEW));

        Map<String, Object> extraKey = valid();
        extraKey.put("components", List.of(Map.of("name", "db", "status", "UP", "script", "x")));
        assertThrows(IllegalArgumentException.class, () -> TelemetryPayloads.validate(extraKey, NOW, SKEW));
    }

    @Test
    void rejectsTooManyComponentsAndMetrics() {
        Map<String, Object> manyComponents = valid();
        List<Map<String, Object>> components = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            components.add(Map.of("name", "c" + i, "status", "UP"));
        }
        manyComponents.put("components", components);
        assertThrows(IllegalArgumentException.class, () -> TelemetryPayloads.validate(manyComponents, NOW, SKEW));

        Map<String, Object> manyMetrics = valid();
        Map<String, Object> metrics = new HashMap<>();
        for (int i = 0; i < 51; i++) {
            metrics.put("m" + i, i);
        }
        manyMetrics.put("metrics", metrics);
        assertThrows(IllegalArgumentException.class, () -> TelemetryPayloads.validate(manyMetrics, NOW, SKEW));
    }

    @Test
    void rejectsInvalidMetricValuesAndHealth() {
        Map<String, Object> stringMetric = valid();
        stringMetric.put("metrics", Map.of("version", "1.0"));
        assertThrows(IllegalArgumentException.class, () -> TelemetryPayloads.validate(stringMetric, NOW, SKEW));

        Map<String, Object> nanMetric = valid();
        Map<String, Object> metrics = new HashMap<>();
        metrics.put("latency", Double.NaN);
        nanMetric.put("metrics", metrics);
        assertThrows(IllegalArgumentException.class, () -> TelemetryPayloads.validate(nanMetric, NOW, SKEW));

        Map<String, Object> badKey = valid();
        badKey.put("metrics", Map.of("Bad Key", 1));
        assertThrows(IllegalArgumentException.class, () -> TelemetryPayloads.validate(badKey, NOW, SKEW));

        Map<String, Object> badHealth = valid();
        badHealth.put("health", "UP");
        assertThrows(IllegalArgumentException.class, () -> TelemetryPayloads.validate(badHealth, NOW, SKEW));

        Map<String, Object> badSkew = valid();
        badSkew.put("clockSkewMs", "soon");
        assertThrows(IllegalArgumentException.class, () -> TelemetryPayloads.validate(badSkew, NOW, SKEW));
    }
}
