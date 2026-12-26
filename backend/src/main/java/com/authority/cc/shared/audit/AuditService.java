package com.authority.cc.shared.audit;

import com.authority.cc.shared.request.CorrelationContext;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuditService {

    private static final String ADVISORY_LOCK_SQL = "select pg_advisory_xact_lock(hashtext('cc_audit_event_chain'))";
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public AuditService(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public List<AuditEventView> list(Long beforeSequence, int limit, AuditFilter filter) {
        StringBuilder sql = new StringBuilder("""
                select sequence, id, occurred_at, actor_type, actor_id, action, target_type, target_id,
                       metadata::text as metadata, correlation_id, hash
                from cc_audit_event where 1 = 1
                """);
        List<Object> params = new java.util.ArrayList<>();
        if (beforeSequence != null) {
            sql.append(" and sequence < ?");
            params.add(beforeSequence);
        }
        if (filter != null) {
            if (filter.targetType() != null) {
                sql.append(" and target_type = ?");
                params.add(filter.targetType());
            }
            if (filter.targetId() != null) {
                sql.append(" and target_id = ?");
                params.add(filter.targetId());
            }
            if (filter.action() != null) {
                sql.append(" and action = ?");
                params.add(filter.action());
            }
        }
        sql.append(" order by sequence desc limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> mapView(rs))
                .list();
    }

    public record AuditFilter(String targetType, String targetId, String action) {
        public static final AuditFilter NONE = new AuditFilter(null, null, null);
    }

    private AuditEventView mapView(java.sql.ResultSet rs) throws java.sql.SQLException {
        Map<String, Object> metadata;
        try {
            metadata = json.readValue(rs.getString("metadata"), MAP_TYPE);
        } catch (Exception e) {
            metadata = Map.of();
        }
        return new AuditEventView(
                rs.getLong("sequence"),
                rs.getObject("id", UUID.class),
                rs.getTimestamp("occurred_at").toInstant(),
                rs.getString("actor_type"),
                rs.getString("actor_id"),
                rs.getString("action"),
                rs.getString("target_type"),
                rs.getString("target_id"),
                metadata,
                rs.getString("correlation_id"),
                rs.getString("hash"));
    }

    public record AuditEventView(
            long sequence,
            UUID id,
            Instant occurredAt,
            String actorType,
            String actorId,
            String action,
            String targetType,
            String targetId,
            Map<String, Object> metadata,
            String correlationId,
            String hash) {}

    /** Lignes d'export avec tous les champs entrant dans le chaînage (L20, CC-ADR-030), ordre séquence croissant. */
    public List<ExportRow> exportRows(AuditFilter filter, int limit) {
        StringBuilder sql = new StringBuilder("""
                select sequence, id, occurred_at, actor_type, actor_id, action, target_type, target_id,
                       metadata::text as metadata, correlation_id, prev_hash, hash
                from cc_audit_event where 1 = 1
                """);
        List<Object> params = new java.util.ArrayList<>();
        if (filter != null) {
            if (filter.targetType() != null) {
                sql.append(" and target_type = ?");
                params.add(filter.targetType());
            }
            if (filter.targetId() != null) {
                sql.append(" and target_id = ?");
                params.add(filter.targetId());
            }
            if (filter.action() != null) {
                sql.append(" and action = ?");
                params.add(filter.action());
            }
        }
        sql.append(" order by sequence asc limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> new ExportRow(
                        rs.getLong("sequence"),
                        rs.getObject("id", UUID.class),
                        rs.getTimestamp("occurred_at").toInstant(),
                        rs.getString("actor_type"),
                        rs.getString("actor_id"),
                        rs.getString("action"),
                        rs.getString("target_type"),
                        rs.getString("target_id"),
                        rs.getString("metadata"),
                        rs.getString("correlation_id"),
                        rs.getString("prev_hash"),
                        rs.getString("hash")))
                .list();
    }

    public record ExportRow(
            long sequence,
            UUID id,
            Instant occurredAt,
            String actorType,
            String actorId,
            String action,
            String targetType,
            String targetId,
            String canonicalMetadata,
            String correlationId,
            String prevHash,
            String hash) {}

    @Transactional
    public UUID append(
            String actorType,
            String actorId,
            String action,
            String targetType,
            String targetId,
            Map<String, String> metadata) {
        jdbc.sql(ADVISORY_LOCK_SQL).query().listOfRows();

        String prevHash = jdbc.sql("select hash from cc_audit_event order by sequence desc limit 1")
                .query(String.class)
                .optional()
                .orElse(AuditHasher.GENESIS);

        UUID id = UUID.randomUUID();
        Instant occurredAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        String canonical = AuditHasher.canonicalMetadata(metadata);
        String correlationId = CorrelationContext.currentId();
        if (correlationId == null) {
            correlationId = UUID.randomUUID().toString();
        }
        String hash = AuditHasher.hash(
                prevHash, id, occurredAt, actorType, actorId, action, targetType, targetId, canonical, correlationId);

        jdbc.sql("""
                insert into cc_audit_event
                  (id, occurred_at, actor_type, actor_id, action, target_type, target_id,
                   metadata, correlation_id, prev_hash, hash)
                values (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?)
                """)
                .param(id)
                .param(Timestamp.from(occurredAt))
                .param(actorType)
                .param(actorId)
                .param(action)
                .param(targetType)
                .param(targetId)
                .param(canonical)
                .param(correlationId)
                .param(prevHash)
                .param(hash)
                .update();
        return id;
    }

    /** Audit d'un rejet : écrit dans une transaction propre, conservé malgré le rollback de l'appelant. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public UUID appendAlways(
            String actorType,
            String actorId,
            String action,
            String targetType,
            String targetId,
            Map<String, String> metadata) {
        return append(actorType, actorId, action, targetType, targetId, metadata);
    }
}
