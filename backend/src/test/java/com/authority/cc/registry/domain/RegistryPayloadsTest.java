package com.authority.cc.registry.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RegistryPayloadsTest {

    private static final Instant NOW = Instant.parse("2026-12-18T10:00:00Z");
    private static final Duration SKEW = Duration.ofMinutes(5);

    private static Map<String, Object> component(String key, String version) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("key", key);
        entry.put("version", version);
        return entry;
    }

    private static Map<String, Object> body(Object components) {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("collectedAt", "2026-12-18T09:58:00Z");
        raw.put("components", components);
        return raw;
    }

    @Test
    void acceptsValidDeclarationAndSortsComponents() {
        List<Map<String, Object>> components = new ArrayList<>();
        components.add(component("sales", "2.1.0"));
        components.add(component("inventory", "1.0.15-beta.1"));
        components.add(component("core", "1.0.0"));
        RegistryPayloads.Declaration declaration = RegistryPayloads.validate(body(components), NOW, SKEW);
        assertEquals(Instant.parse("2026-12-18T09:58:00Z"), declaration.collectedAt());
        assertEquals(
                List.of(
                        new RegistryPayloads.Component("core", "1.0.0"),
                        new RegistryPayloads.Component("inventory", "1.0.15-beta.1"),
                        new RegistryPayloads.Component("sales", "2.1.0")),
                declaration.components());
    }

    @Test
    void rejectsUnknownFields() {
        Map<String, Object> raw = body(List.of(component("core", "1.0.0")));
        raw.put("extra", true);
        assertThrows(IllegalArgumentException.class, () -> RegistryPayloads.validate(raw, NOW, SKEW));

        Map<String, Object> item = component("core", "1.0.0");
        item.put("path", "/opt/app");
        assertThrows(
                IllegalArgumentException.class,
                () -> RegistryPayloads.validate(body(List.of(item)), NOW, SKEW));
    }

    @Test
    void rejectsMissingOrInvalidCollectedAt() {
        Map<String, Object> missing = body(List.of(component("core", "1.0.0")));
        missing.remove("collectedAt");
        assertThrows(IllegalArgumentException.class, () -> RegistryPayloads.validate(missing, NOW, SKEW));

        Map<String, Object> malformed = body(List.of(component("core", "1.0.0")));
        malformed.put("collectedAt", "yesterday");
        assertThrows(IllegalArgumentException.class, () -> RegistryPayloads.validate(malformed, NOW, SKEW));

        Map<String, Object> skewed = body(List.of(component("core", "1.0.0")));
        skewed.put("collectedAt", NOW.minus(Duration.ofMinutes(6)).toString());
        assertThrows(IllegalArgumentException.class, () -> RegistryPayloads.validate(skewed, NOW, SKEW));
    }

    @Test
    void rejectsInvalidComponentLists() {
        assertThrows(IllegalArgumentException.class, () -> RegistryPayloads.validate(body(List.of()), NOW, SKEW));
        List<Map<String, Object>> tooMany = new ArrayList<>();
        for (int i = 0; i < 101; i++) {
            tooMany.add(component("component" + i, "1.0.0"));
        }
        assertThrows(IllegalArgumentException.class, () -> RegistryPayloads.validate(body(tooMany), NOW, SKEW));
        assertThrows(
                IllegalArgumentException.class,
                () -> RegistryPayloads.validate(
                        body(List.of(component("core", "1.0.0"), component("core", "2.0.0"))), NOW, SKEW));
        assertThrows(
                IllegalArgumentException.class,
                () -> RegistryPayloads.validate(body(List.of(component("Core", "1.0.0"))), NOW, SKEW));
        assertThrows(
                IllegalArgumentException.class,
                () -> RegistryPayloads.validate(body("core"), NOW, SKEW));
    }

    @Test
    void rejectsInvalidVersions() {
        for (String version : List.of("1.0", "v1.0.0", "1.0.0-", "1.0.0+build", "latest", "")) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> RegistryPayloads.validate(body(List.of(component("core", version))), NOW, SKEW),
                    "expected rejection for version " + version);
        }
        RegistryPayloads.Declaration declaration = RegistryPayloads.validate(
                body(List.of(component("core", "1.0.15-rc.1"))), NOW, SKEW);
        assertEquals("1.0.15-rc.1", declaration.components().get(0).version());
    }

    @Test
    void normalizesGovernanceInputs() {
        assertEquals("core", ComponentGovernance.requireKey(" core "));
        assertThrows(IllegalArgumentException.class, () -> ComponentGovernance.requireKey("Core"));
        assertThrows(IllegalArgumentException.class, () -> ComponentGovernance.requireKey(""));
        assertEquals("DEPRECATED", ComponentGovernance.normalizeLifecycle(" deprecated "));
        assertEquals("SUPPORTED", ComponentGovernance.normalizeLifecycle("SUPPORTED"));
        assertEquals("RETIRED", ComponentGovernance.normalizeLifecycle("RETIRED"));
        assertThrows(IllegalArgumentException.class, () -> ComponentGovernance.normalizeLifecycle("REMOVED"));
        assertNull(ComponentGovernance.normalizeNote("   "));
        assertNull(ComponentGovernance.normalizeNote(null));
        assertEquals("fin de support", ComponentGovernance.normalizeNote("  fin de support  "));
        assertThrows(
                IllegalArgumentException.class,
                () -> ComponentGovernance.normalizeNote("x".repeat(501)));
    }
}
