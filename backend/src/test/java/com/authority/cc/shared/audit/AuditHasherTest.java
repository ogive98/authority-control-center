package com.authority.cc.shared.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AuditHasherTest {

    @Test
    void canonicalMetadataSortsKeysAndEscapesValues() {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("z", "last");
        metadata.put("a", "quote\"slash\\tab\t");
        String canonical = AuditHasher.canonicalMetadata(metadata);
        assertEquals("{\"a\":\"quote\\\"slash\\\\tab\\t\",\"z\":\"last\"}", canonical);
        assertEquals("{}", AuditHasher.canonicalMetadata(Map.of()));
        assertEquals("{}", AuditHasher.canonicalMetadata(null));
    }

    @Test
    void canonicalMetadataEscapesControlCharacters() {
        assertEquals("{\"k\":\"\\u0001\"}", AuditHasher.canonicalMetadata(Map.of("k", "\u0001")));
    }

    @Test
    void canonicalMetadataIsOrderIndependent() {
        Map<String, String> first = new LinkedHashMap<>();
        first.put("b", "2");
        first.put("a", "1");
        Map<String, String> second = new LinkedHashMap<>();
        second.put("a", "1");
        second.put("b", "2");
        assertEquals(AuditHasher.canonicalMetadata(first), AuditHasher.canonicalMetadata(second));
    }

    @Test
    void hashIsDeterministicAndSensitiveToEveryField() {
        UUID id = UUID.randomUUID();
        Instant at = Instant.parse("2026-12-17T10:00:00Z");
        String base = AuditHasher.hash(
                AuditHasher.GENESIS, id, at, "OPERATOR", "op-1", "ACTION", "TARGET", "t-1", "{}", "corr-1");
        String same = AuditHasher.hash(
                AuditHasher.GENESIS, id, at, "OPERATOR", "op-1", "ACTION", "TARGET", "t-1", "{}", "corr-1");
        assertEquals(base, same);
        assertEquals(64, base.length());
        assertTrue(base.matches("[0-9a-f]{64}"));
        assertNotEquals(
                base,
                AuditHasher.hash(
                        AuditHasher.GENESIS, id, at, "OPERATOR", "op-1", "ACTION", "TARGET", "t-1", "{}", "corr-2"));
        assertNotEquals(
                base,
                AuditHasher.hash(
                        AuditHasher.GENESIS, id, at, "OPERATOR", "op-1", "ACTION", "TARGET", "t-1", "{\"a\":\"1\"}", "corr-1"));
        assertNotEquals(
                base,
                AuditHasher.hash(
                        "prev", id, at, "OPERATOR", "op-1", "ACTION", "TARGET", "t-1", "{}", "corr-1"));
    }
}
