package com.authority.cc.shared.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.authority.cc.shared.audit.AuditChainVerifier.Result;
import com.authority.cc.shared.audit.AuditChainVerifier.Row;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AuditChainVerifierTest {

    @Test
    void acceptsAnUntamperedChain() {
        List<Row> rows = chain(5);
        Result result = AuditChainVerifier.verify(rows.iterator());
        assertTrue(result.valid());
        assertEquals(5, result.events());
        assertEquals(5, result.headSequence());
        assertEquals(rows.get(4).hash(), result.headHash());
    }

    @Test
    void acceptsAnEmptyTable() {
        Result result = AuditChainVerifier.verify(List.<Row>of().iterator());
        assertTrue(result.valid());
        assertEquals(0, result.events());
    }

    @Test
    void detectsAModifiedField() {
        List<Row> rows = chain(4);
        Row row = rows.get(2);
        rows.set(2, copy(row, "OPERATOR_LOGIN_FAILED", row.hash()));
        Result result = AuditChainVerifier.verify(rows.iterator());
        assertFalse(result.valid());
        assertEquals(3, result.brokenSequence());
        assertTrue(result.reason().startsWith("HASH_MISMATCH"));
    }

    @Test
    void detectsAModifiedStoredHash() {
        List<Row> rows = chain(4);
        Row row = rows.get(1);
        rows.set(1, copy(row, row.action(), "00".repeat(32)));
        Result result = AuditChainVerifier.verify(rows.iterator());
        assertFalse(result.valid());
        assertTrue(result.reason().startsWith("HASH_MISMATCH"));
    }

    @Test
    void detectsADeletedRowByTheSequenceGap() {
        List<Row> rows = chain(5);
        rows.remove(2);
        Result result = AuditChainVerifier.verify(rows.iterator());
        assertFalse(result.valid());
        assertEquals(4, result.brokenSequence());
        assertTrue(result.reason().startsWith("SEQUENCE_GAP"));
    }

    @Test
    void detectsUnreadableMetadata() {
        List<Row> rows = chain(3);
        Row row = rows.get(1);
        rows.set(1, new Row(
                row.sequence(), row.id(), row.occurredAt(), row.actorType(), row.actorId(), row.action(),
                row.targetType(), row.targetId(), null, row.correlationId(), row.prevHash(), row.hash()));
        Result result = AuditChainVerifier.verify(rows.iterator());
        assertFalse(result.valid());
        assertTrue(result.reason().startsWith("METADATA_UNREADABLE"));
    }

    private static Row copy(Row row, String action, String hash) {
        return new Row(
                row.sequence(), row.id(), row.occurredAt(), row.actorType(), row.actorId(), action,
                row.targetType(), row.targetId(), row.metadata(), row.correlationId(), row.prevHash(), hash);
    }

    private static List<Row> chain(int size) {
        List<Row> rows = new ArrayList<>();
        String previousHash = AuditHasher.GENESIS;
        Instant base = Instant.parse("2026-12-19T09:00:00Z").truncatedTo(ChronoUnit.MICROS);
        for (int i = 0; i < size; i++) {
            UUID id = UUID.nameUUIDFromBytes(("event-" + i).getBytes());
            Instant occurredAt = base.plusSeconds(i);
            Map<String, String> metadata = i % 2 == 0 ? Map.of("reason", "ok") : Map.of();
            String hash = AuditHasher.hash(
                    previousHash,
                    id,
                    occurredAt,
                    "OPERATOR",
                    "operator-1",
                    "OPERATOR_LOGIN_SUCCEEDED",
                    "OPERATOR",
                    "operator-1",
                    AuditHasher.canonicalMetadata(metadata),
                    "trace-" + i);
            rows.add(new Row(
                    i + 1, id, occurredAt, "OPERATOR", "operator-1", "OPERATOR_LOGIN_SUCCEEDED",
                    "OPERATOR", "operator-1", metadata, "trace-" + i, previousHash, hash));
            previousHash = hash;
        }
        return rows;
    }
}
