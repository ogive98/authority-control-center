package com.authority.cc.shared.crypto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CanonicalJsonTest {

    @Test
    void sortsKeysRecursivelyWithoutSpaces() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("b", "x");
        payload.put("a", Map.of("z", 1, "y", List.of("k")));
        assertEquals("{\"a\":{\"y\":[\"k\"],\"z\":1},\"b\":\"x\"}", CanonicalJson.of(payload));
    }

    @Test
    void isStableRegardlessOfInsertionOrder() {
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("plan", "PRO");
        first.put("graceDays", 7);
        first.put("customerName", "Client");
        Map<String, Object> second = new LinkedHashMap<>();
        second.put("customerName", "Client");
        second.put("graceDays", 7);
        second.put("plan", "PRO");
        assertEquals(CanonicalJson.of(first), CanonicalJson.of(second));
        assertTrue(CanonicalJson.of(first).contains("\"customerName\":\"Client\""));
    }
}
