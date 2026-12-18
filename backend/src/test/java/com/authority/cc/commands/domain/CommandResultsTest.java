package com.authority.cc.commands.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CommandResultsTest {

    @Test
    void normalizesValidResult() {
        Map<String, Object> normalized = CommandResults.normalize(Map.of(
                "status", "SUCCEEDED",
                "summary", "Health check completed",
                "data", Map.of("version", "1.0.15", "healthy", true, "count", 3)));
        assertEquals("SUCCEEDED", normalized.get("status"));
        assertEquals("Health check completed", normalized.get("summary"));
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) normalized.get("data");
        assertEquals("1.0.15", data.get("version"));
        assertEquals(true, data.get("healthy"));
        assertEquals(3L, data.get("count"));
    }

    @Test
    void summaryAndDataAreOptional() {
        assertEquals(Map.of("status", "FAILED"), CommandResults.normalize(Map.of("status", "FAILED")));
    }

    @Test
    void rejectsUnknownFieldsAndInvalidStatus() {
        assertThrows(
                IllegalArgumentException.class,
                () -> CommandResults.normalize(Map.of("status", "SUCCEEDED", "output", "raw")));
        assertThrows(IllegalArgumentException.class, () -> CommandResults.normalize(Map.of("status", "RUNNING")));
        assertThrows(IllegalArgumentException.class, () -> CommandResults.normalize(Map.of()));
        assertThrows(IllegalArgumentException.class, () -> CommandResults.normalize(null));
    }

    @Test
    void rejectsOversizedOrNestedData() {
        assertThrows(
                IllegalArgumentException.class,
                () -> CommandResults.normalize(Map.of("status", "SUCCEEDED", "summary", "x".repeat(501))));
        assertThrows(
                IllegalArgumentException.class,
                () -> CommandResults.normalize(
                        Map.of("status", "SUCCEEDED", "data", Map.of("nested", Map.of("a", 1)))));
        assertThrows(
                IllegalArgumentException.class,
                () -> CommandResults.normalize(
                        Map.of("status", "SUCCEEDED", "data", Map.of("BadKey", "x"))));
        assertThrows(
                IllegalArgumentException.class,
                () -> CommandResults.normalize(
                        Map.of("status", "SUCCEEDED", "data", Map.of("text", "x".repeat(201)))));
    }

    @Test
    void boundsDataEntryCount() {
        java.util.Map<String, Object> data = new java.util.HashMap<>();
        for (int i = 0; i < 31; i++) {
            data.put("k" + i, i);
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> CommandResults.normalize(Map.of("status", "SUCCEEDED", "data", data)));
        Set<String> allowed = Set.of("status", "summary", "data");
        assertEquals(3, allowed.size());
        assertFalse(CommandResults.normalize(Map.of("status", "SUCCEEDED", "data", Map.of("a", 1)))
                .get("data")
                .toString()
                .isEmpty());
    }
}
