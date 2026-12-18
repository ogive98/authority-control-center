package com.authority.cc.entitlements.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EntitlementsTest {

    @Test
    void normalizesModulesToSortedLowercaseUniqueList() {
        List<String> normalized = Entitlements.normalizeModules(List.of(" Invoicing ", "accounting", "invoicing"));
        assertEquals(List.of("accounting", "invoicing"), normalized);
        assertEquals(List.of(), Entitlements.normalizeModules(null));
    }

    @Test
    void rejectsInvalidModules() {
        assertThrows(IllegalArgumentException.class, () -> Entitlements.normalizeModules(List.of("Bad Key")));
        assertThrows(IllegalArgumentException.class, () -> Entitlements.normalizeModules(List.of("1st")));
        assertThrows(IllegalArgumentException.class, () -> Entitlements.normalizeModules(List.of(" ")));
        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            tooMany.add("m" + i);
        }
        assertThrows(IllegalArgumentException.class, () -> Entitlements.normalizeModules(tooMany));
    }

    @Test
    void normalizesLimitsSortedAndBounded() {
        Map<String, Long> raw = new HashMap<>();
        raw.put(" Max_Users ", 100L);
        raw.put("seats", 0L);
        Map<String, Long> normalized = Entitlements.normalizeLimits(raw);
        assertEquals(List.of("max_users", "seats"), new ArrayList<>(normalized.keySet()));
        assertEquals(100L, normalized.get("max_users"));
        assertEquals(Map.of(), Entitlements.normalizeLimits(null));
    }

    @Test
    void rejectsInvalidLimits() {
        assertThrows(IllegalArgumentException.class, () -> Entitlements.normalizeLimits(Map.of("seats", -1L)));
        assertThrows(
                IllegalArgumentException.class, () -> Entitlements.normalizeLimits(Map.of("seats", 1_000_000_001L)));
        assertThrows(IllegalArgumentException.class, () -> Entitlements.normalizeLimits(Map.of("Bad Key", 1L)));
        Map<String, Long> nullValue = new HashMap<>();
        nullValue.put("seats", null);
        assertThrows(IllegalArgumentException.class, () -> Entitlements.normalizeLimits(nullValue));
        assertTrue(Arrays.asList("a", "b").contains("a"));
    }
}
