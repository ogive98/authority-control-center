package com.authority.cc.audit.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class AuditAnchorStore {

    private final JdbcClient jdbc;

    public AuditAnchorStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(AnchorRow row) {
        jdbc.sql("""
                        insert into cc_audit_anchor
                            (anchor_id, created_at, head_sequence, head_hash, event_count,
                             prev_anchor_hash, anchor_hash, key_id, signature, trigger_kind, actor_id, reason)
                        values
                            (:anchorId, :createdAt, :headSequence, :headHash, :eventCount,
                             :prevAnchorHash, :anchorHash, :keyId, :signature, :triggerKind, :actorId, :reason)
                        """)
                .param("anchorId", row.anchorId())
                .param("createdAt", OffsetDateTime.ofInstant(row.createdAt(), ZoneOffset.UTC))
                .param("headSequence", row.headSequence())
                .param("headHash", row.headHash())
                .param("eventCount", row.eventCount())
                .param("prevAnchorHash", row.prevAnchorHash())
                .param("anchorHash", row.anchorHash())
                .param("keyId", row.keyId())
                .param("signature", row.signature())
                .param("triggerKind", row.triggerKind())
                .param("actorId", row.actorId())
                .param("reason", row.reason())
                .update();
    }

    public Optional<AnchorRow> findLatest() {
        return jdbc.sql("select * from cc_audit_anchor order by sequence desc limit 1")
                .query(this::map)
                .optional();
    }

    public Optional<AnchorRow> findByAnchorId(UUID anchorId) {
        return jdbc.sql("select * from cc_audit_anchor where anchor_id = :anchorId")
                .param("anchorId", anchorId)
                .query(this::map)
                .optional();
    }

    public List<AnchorRow> listDesc(int limit, Long beforeSequence) {
        if (beforeSequence == null) {
            return jdbc.sql("select * from cc_audit_anchor order by sequence desc limit :limit")
                    .param("limit", limit)
                    .query(this::map)
                    .list();
        }
        return jdbc.sql("select * from cc_audit_anchor where sequence < :before order by sequence desc limit :limit")
                .param("before", beforeSequence)
                .param("limit", limit)
                .query(this::map)
                .list();
    }

    public List<AnchorRow> listAsc() {
        return jdbc.sql("select * from cc_audit_anchor order by sequence asc")
                .query(this::map)
                .list();
    }

    public long count() {
        return jdbc.sql("select count(*) from cc_audit_anchor").query(Long.class).single();
    }

    public AuditHead head() {
        Optional<HeadRow> latest = jdbc.sql("select sequence, hash from cc_audit_event order by sequence desc limit 1")
                .query((rs, n) -> new HeadRow(rs.getLong("sequence"), rs.getString("hash")))
                .optional();
        long count = jdbc.sql("select count(*) from cc_audit_event").query(Long.class).single();
        return latest.map(row -> new AuditHead(row.sequence(), row.hash(), count))
                .orElseGet(() -> new AuditHead(0, com.authority.cc.audit.domain.AuditAnchor.GENESIS, count));
    }

    public boolean hasSubstantiveEventsAfter(long sequence) {
        return jdbc.sql("select count(*) from cc_audit_event where sequence > :sequence and action <> 'AUDIT_ANCHOR_SEALED'")
                .param("sequence", sequence)
                .query(Long.class)
                .single() > 0;
    }

    private AnchorRow map(ResultSet rs, int rowNum) throws SQLException {
        return new AnchorRow(
                rs.getLong("sequence"),
                rs.getObject("anchor_id", UUID.class),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                rs.getLong("head_sequence"),
                rs.getString("head_hash"),
                rs.getLong("event_count"),
                rs.getString("prev_anchor_hash"),
                rs.getString("anchor_hash"),
                rs.getString("key_id"),
                rs.getString("signature"),
                rs.getString("trigger_kind"),
                rs.getString("actor_id"),
                rs.getString("reason"));
    }

    public record AuditHead(long sequence, String hash, long eventCount) {}

    private record HeadRow(long sequence, String hash) {}

    public record AnchorRow(
            long sequence,
            UUID anchorId,
            Instant createdAt,
            long headSequence,
            String headHash,
            long eventCount,
            String prevAnchorHash,
            String anchorHash,
            String keyId,
            String signature,
            String triggerKind,
            String actorId,
            String reason) {}
}
