package com.authority.cc.shared.audit;

import java.time.Instant;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/** Vérifie le chaînage et l'empreinte de chaque ligne de la table d'audit. */
public final class AuditChainVerifier {

    public record Row(
            long sequence,
            UUID id,
            Instant occurredAt,
            String actorType,
            String actorId,
            String action,
            String targetType,
            String targetId,
            Map<String, String> metadata,
            String correlationId,
            String prevHash,
            String hash) {}

    public record Result(
            boolean valid,
            long events,
            long brokenSequence,
            String reason,
            long headSequence,
            String headHash) {}

    private AuditChainVerifier() {}

    public static Result verify(Iterator<Row> rows) {
        long count = 0;
        long previousSequence = 0;
        String previousHash = AuditHasher.GENESIS;
        Row last = null;
        while (rows.hasNext()) {
            Row row = rows.next();
            if (row.sequence() != previousSequence + 1) {
                return broken(row, count, "SEQUENCE_GAP", "expected sequence " + (previousSequence + 1));
            }
            if (!previousHash.equals(row.prevHash())) {
                return broken(row, count, "PREV_HASH_MISMATCH", "does not reference the previous event hash");
            }
            if (row.metadata() == null) {
                return broken(row, count, "METADATA_UNREADABLE", "metadata is not a map of strings");
            }
            String expected = AuditHasher.hash(
                    row.prevHash(),
                    row.id(),
                    row.occurredAt(),
                    row.actorType(),
                    row.actorId(),
                    row.action(),
                    row.targetType(),
                    row.targetId(),
                    AuditHasher.canonicalMetadata(row.metadata()),
                    row.correlationId());
            if (!expected.equals(row.hash())) {
                return broken(row, count, "HASH_MISMATCH", "stored hash differs from the recomputed hash");
            }
            count++;
            previousSequence = row.sequence();
            previousHash = row.hash();
            last = row;
        }
        return new Result(true, count, 0, null, last == null ? 0 : last.sequence(), last == null ? AuditHasher.GENESIS : last.hash());
    }

    private static Result broken(Row row, long verifiedBefore, String reason, String detail) {
        return new Result(false, verifiedBefore, row.sequence(), reason + ": " + detail, 0, null);
    }
}
