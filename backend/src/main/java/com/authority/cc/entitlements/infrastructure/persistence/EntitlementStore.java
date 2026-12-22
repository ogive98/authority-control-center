package com.authority.cc.entitlements.infrastructure.persistence;

import com.authority.cc.entitlements.domain.EntitlementAssignment;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class EntitlementStore {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private static final String COLUMNS =
            "id, customer_id, instance_id, edition_code, status, effective_from, expires_at,"
                    + " assignment_version, key_id, document, document_hash, assigned_by, assigned_at,"
                    + " revoked_at, revoked_reason";

    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final RowMapper<EntitlementAssignment> mapper;

    public EntitlementStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
        this.mapper = (rs, rowNum) -> map(rs);
    }

    private EntitlementAssignment map(ResultSet rs) throws SQLException {
        UUID id = rs.getObject("id", UUID.class);
        Map<String, Object> document;
        try {
            document = json.readValue(rs.getString("document"), MAP_TYPE);
        } catch (Exception e) {
            throw new IllegalStateException("Stored entitlement document is unreadable", e);
        }
        return new EntitlementAssignment(
                id,
                rs.getObject("customer_id", UUID.class),
                rs.getObject("instance_id", UUID.class),
                rs.getString("edition_code"),
                rs.getString("status"),
                rs.getTimestamp("effective_from").toInstant(),
                rs.getTimestamp("expires_at").toInstant(),
                rs.getInt("assignment_version"),
                rs.getString("key_id"),
                modulesOf(id),
                limitsOf(id),
                document,
                rs.getString("document_hash"),
                rs.getObject("assigned_by", UUID.class),
                rs.getTimestamp("assigned_at").toInstant(),
                instantOrNull(rs, "revoked_at"),
                rs.getString("revoked_reason"));
    }

    private static Instant instantOrNull(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }

    private List<String> modulesOf(UUID assignmentId) {
        return jdbc.sql("select module_key from cc_entitlement_module where assignment_id = ? order by module_key")
                .param(assignmentId)
                .query(String.class)
                .list();
    }

    private Map<String, Long> limitsOf(UUID assignmentId) {
        Map<String, Long> limits = new LinkedHashMap<>();
        jdbc.sql("select limit_key, limit_value from cc_entitlement_limit where assignment_id = ? order by limit_key")
                .param(assignmentId)
                .query(rs -> {
                    limits.put(rs.getString("limit_key"), rs.getLong("limit_value"));
                });
        return limits;
    }

    public void insert(EntitlementAssignment assignment, String documentJson) {
        jdbc.sql("""
                insert into cc_entitlement_assignment
                  (id, customer_id, instance_id, edition_code, status, effective_from, expires_at,
                   assignment_version, key_id, document, document_hash, assigned_at, assigned_by)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?)
                """)
                .params(
                        assignment.id(),
                        assignment.customerId(),
                        assignment.instanceId(),
                        assignment.editionCode(),
                        assignment.status(),
                        Timestamp.from(assignment.effectiveFrom()),
                        Timestamp.from(assignment.expiresAt()),
                        assignment.assignmentVersion(),
                        assignment.keyId(),
                        documentJson,
                        assignment.documentHash(),
                        Timestamp.from(assignment.assignedAt()),
                        assignment.assignedBy())
                .update();
        for (String module : assignment.modules()) {
            jdbc.sql("insert into cc_entitlement_module (assignment_id, module_key) values (?, ?)")
                    .params(assignment.id(), module)
                    .update();
        }
        for (Map.Entry<String, Long> limit : assignment.limits().entrySet()) {
            jdbc.sql("insert into cc_entitlement_limit (assignment_id, limit_key, limit_value) values (?, ?, ?)")
                    .params(assignment.id(), limit.getKey(), limit.getValue())
                    .update();
        }
    }

    public Optional<EntitlementAssignment> findById(UUID id) {
        return jdbc.sql("select " + COLUMNS + " from cc_entitlement_assignment where id = ?")
                .param(id)
                .query(mapper)
                .optional();
    }

    public Optional<EntitlementAssignment> findAssignedByInstance(UUID instanceId) {
        return jdbc.sql("select " + COLUMNS + """
                 from cc_entitlement_assignment
                where instance_id = ? and status = 'ASSIGNED'
                order by assignment_version desc limit 1
                """)
                .param(instanceId)
                .query(mapper)
                .optional();
    }

    public int nextVersion(UUID instanceId) {
        Integer max = jdbc.sql("""
                select coalesce(max(assignment_version), 0) from cc_entitlement_assignment where instance_id = ?
                """)
                .param(instanceId)
                .query(Integer.class)
                .single();
        return max + 1;
    }

    public List<EntitlementAssignment> list(Instant before, int limit, String editionCode, UUID instanceId) {
        StringBuilder sql = new StringBuilder("select " + COLUMNS + " from cc_entitlement_assignment where 1 = 1");
        List<Object> params = new ArrayList<>();
        if (editionCode != null) {
            sql.append(" and edition_code = ?");
            params.add(editionCode);
        }
        if (instanceId != null) {
            sql.append(" and instance_id = ?");
            params.add(instanceId);
        }
        if (before != null) {
            sql.append(" and assigned_at < ?");
            params.add(Timestamp.from(before));
        }
        sql.append(" order by assigned_at desc, id desc limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString())
                .params(params)
                .query(mapper)
                .list();
    }

    public int revoke(UUID id, Instant now, String reason) {
        return jdbc.sql("""
                update cc_entitlement_assignment set status = 'REVOKED', revoked_at = ?, revoked_reason = ?
                where id = ? and status = 'ASSIGNED'
                """)
                .params(Timestamp.from(now), reason, id)
                .update();
    }

    public void insertEvent(
            UUID assignmentId, String eventType, String actorId, Instant occurredAt, String metadataJson) {
        jdbc.sql("""
                insert into cc_entitlement_event (assignment_id, event_type, actor_id, occurred_at, metadata)
                values (?, ?, ?, ?, ?::jsonb)
                """)
                .params(assignmentId, eventType, actorId, Timestamp.from(occurredAt), metadataJson)
                .update();
    }

    public List<EventRecord> listEvents(UUID assignmentId) {
        return jdbc.sql("""
                select id, event_type, actor_id, occurred_at, metadata::text as metadata
                from cc_entitlement_event where assignment_id = ? order by occurred_at, id
                """)
                .param(assignmentId)
                .query((rs, rowNum) -> new EventRecord(
                        rs.getLong("id"),
                        rs.getString("event_type"),
                        rs.getString("actor_id"),
                        rs.getTimestamp("occurred_at").toInstant(),
                        readMetadata(rs.getString("metadata"))))
                .list();
    }

    private Map<String, Object> readMetadata(String raw) {
        try {
            return json.readValue(raw == null ? "{}" : raw, MAP_TYPE);
        } catch (Exception e) {
            return Map.of();
        }
    }

    public record EventRecord(long id, String type, String actorId, Instant occurredAt, Map<String, Object> metadata) {}
}
