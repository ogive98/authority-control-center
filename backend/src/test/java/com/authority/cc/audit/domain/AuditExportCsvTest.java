package com.authority.cc.audit.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AuditExportCsvTest {

    private static final UUID ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final Instant OCCURRED_AT = Instant.parse("2026-12-26T06:00:00.123456Z");
    private static final String PREV_HASH = "0".repeat(64);
    private static final String HASH = "a".repeat(64);

    private static AuditExportCsv.Row row(String canonicalMetadata) {
        return new AuditExportCsv.Row(
                7L, ID, OCCURRED_AT, "OPERATOR", "ops-1", "RETENTION_PURGED",
                "RETENTION", "platform", canonicalMetadata, "corr-1", PREV_HASH, HASH);
    }

    @Test
    void emptyExportIsHeaderOnly() {
        assertEquals(
                "sequence,id,occurredAt,actorType,actorId,action,targetType,targetId,metadata,correlationId,prevHash,hash\r\n",
                AuditExportCsv.render(List.of()));
    }

    @Test
    void rowCarriesChainFieldsInSequenceOrder() {
        String csv = AuditExportCsv.render(List.of(row("{}")));
        String[] lines = csv.split("\r\n");
        assertEquals(2, lines.length);
        assertEquals(
                "7," + ID + ",2026-12-26T06:00:00.123456Z,OPERATOR,ops-1,RETENTION_PURGED,"
                        + "RETENTION,platform,{},corr-1," + PREV_HASH + "," + HASH,
                lines[1]);
    }

    @Test
    void canonicalMetadataJsonIsQuotedAndDoubled() {
        String csv = AuditExportCsv.render(List.of(row("{\"total\":\"3\"}")));
        assertTrue(csv.contains("\"{\"\"total\"\":\"\"3\"\"}\""));
    }

    @Test
    void nullFieldsBecomeEmptyCells() {
        AuditExportCsv.Row sparse = new AuditExportCsv.Row(
                1L, ID, OCCURRED_AT, "SYSTEM", "retention-scheduler", "RETENTION_PURGED",
                "RETENTION", "platform", "{}", null, PREV_HASH, HASH);
        String line = AuditExportCsv.render(List.of(sparse)).split("\r\n")[1];
        assertTrue(line.contains(",{},," + PREV_HASH + "," + HASH));
    }
}