package com.authority.cc.commands.infrastructure.persistence;

import com.authority.cc.commands.domain.Command;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Repository
public class CommandStore {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private static final String COLUMNS =
            "id, operation_id, installation_id, instance_id, command_type, schema_version, issued_at,"
                    + " expires_at, nonce, idempotency_key, parameters, policy_context, key_id, document,"
                    + " document_hash, status, delivered_at, completed_at, result, created_by, created_at";
    private static final String C_COLUMNS =
            "c.id, c.operation_id, c.installation_id, c.instance_id, c.command_type, c.schema_version,"
                    + " c.issued_at, c.expires_at, c.nonce, c.idempotency_key, c.parameters, c.policy_context,"
                    + " c.key_id, c.document, c.document_hash, c.status, c.delivered_at, c.completed_at,"
                    + " c.result, c.created_by, c.created_at";

    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final RowMapper<Command> mapper;

    public CommandStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
        this.mapper = (rs, rowNum) -> map(rs);
    }

    private Command map(ResultSet rs) throws SQLException {
        return new Command(
                rs.getObject("id", UUID.class),
                rs.getObject("operation_id", UUID.class),
                rs.getObject("installation_id", UUID.class),
                rs.getObject("instance_id", UUID.class),
                rs.getString("command_type"),
                rs.getInt("schema_version"),
                rs.getTimestamp("issued_at").toInstant(),
                rs.getTimestamp("expires_at").toInstant(),
                rs.getString("nonce"),
                rs.getString("idempotency_key"),
                readMap(rs.getString("parameters")),
                readMap(rs.getString("policy_context")),
                rs.getString("key_id"),
                readMap(rs.getString("document")),
                rs.getString("document_hash"),
                rs.getString("status"),
                instantOrNull(rs, "delivered_at"),
                instantOrNull(rs, "completed_at"),
                readNullableMap(rs.getString("result")),
                rs.getObject("created_by", UUID.class),
                rs.getTimestamp("created_at").toInstant());
    }

    private static Instant instantOrNull(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }

    private Map<String, Object> readMap(String raw) {
        try {
            return json.readValue(raw == null ? "{}" : raw, MAP_TYPE);
        } catch (Exception e) {
            throw new IllegalStateException("Stored command JSON is unreadable", e);
        }
    }

    private Map<String, Object> readNullableMap(String raw) {
        return raw == null ? null : readMap(raw);
    }

    public void insert(Command c, String documentJson, String parametersJson, String policyContextJson) {
        jdbc.sql("""
                insert into cc_command
                  (id, operation_id, installation_id, instance_id, command_type, schema_version,
                   issued_at, expires_at, nonce, idempotency_key, parameters, policy_context,
                   key_id, document, document_hash, status, created_by, created_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?::jsonb, ?, ?, ?, ?)
                """)
                .params(
                        c.id(),
                        c.operationId(),
                        c.installationId(),
                        c.instanceId(),
                        c.commandType(),
                        c.schemaVersion(),
                        Timestamp.from(c.issuedAt()),
                        Timestamp.from(c.expiresAt()),
                        c.nonce(),
                        c.idempotencyKey(),
                        parametersJson,
                        policyContextJson,
                        c.keyId(),
                        documentJson,
                        c.documentHash(),
                        c.status(),
                        c.createdBy(),
                        Timestamp.from(c.createdAt()))
                .update();
    }

    public Optional<Command> findById(UUID id) {
        return jdbc.sql("select " + COLUMNS + " from cc_command where id = ?").param(id).query(mapper).optional();
    }

    public List<Command> list(
            Instant before,
            int limit,
            String editionCode,
            UUID instanceId,
            UUID installationId,
            String status) {
        StringBuilder sql = new StringBuilder(
                "select " + C_COLUMNS + " from cc_command c join cc_managed_instance i on i.id = c.instance_id where 1 = 1");
        List<Object> params = new ArrayList<>();
        if (editionCode != null) {
            sql.append(" and i.edition_code = ?");
            params.add(editionCode);
        }
        if (instanceId != null) {
            sql.append(" and c.instance_id = ?");
            params.add(instanceId);
        }
        if (installationId != null) {
            sql.append(" and c.installation_id = ?");
            params.add(installationId);
        }
        if (status != null) {
            sql.append(" and c.status = ?");
            params.add(status);
        }
        if (before != null) {
            sql.append(" and c.issued_at < ?");
            params.add(Timestamp.from(before));
        }
        sql.append(" order by c.issued_at desc, c.id desc limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString()).params(params).query(mapper).list();
    }

    public List<UUID> findStale(Instant now) {
        return jdbc.sql("""
                select id from cc_command
                where status in ('ISSUED', 'DELIVERED') and expires_at <= ?
                order by expires_at, id limit 200
                """)
                .param(Timestamp.from(now))
                .query(UUID.class)
                .list();
    }

    public int markExpired(UUID id, Instant now) {
        return jdbc.sql("""
                update cc_command set status = 'EXPIRED', completed_at = ?
                where id = ? and status in ('ISSUED', 'DELIVERED') and expires_at <= ?
                """)
                .params(Timestamp.from(now), id, Timestamp.from(now))
                .update();
    }

    public List<Command> findDeliverable(UUID installationId, Instant now, int limit) {
        return jdbc.sql("select " + COLUMNS + """
                 from cc_command
                where installation_id = ? and status in ('ISSUED', 'DELIVERED') and expires_at > ?
                order by issued_at, id limit ?
                """)
                .params(installationId, Timestamp.from(now), limit)
                .query(mapper)
                .list();
    }

    public int markDelivered(UUID id, Instant now) {
        return jdbc.sql("""
                update cc_command set status = 'DELIVERED', delivered_at = coalesce(delivered_at, ?)
                where id = ? and status = 'ISSUED' and expires_at > ?
                """)
                .params(Timestamp.from(now), id, Timestamp.from(now))
                .update();
    }

    public int complete(UUID id, UUID installationId, String status, Instant now, String resultJson) {
        return jdbc.sql("""
                update cc_command set status = ?, completed_at = ?, result = ?::jsonb
                where id = ? and installation_id = ? and status = 'DELIVERED' and expires_at > ?
                """)
                .params(status, Timestamp.from(now), resultJson, id, installationId, Timestamp.from(now))
                .update();
    }

    public int cancel(UUID id, Instant now) {
        return jdbc.sql("""
                update cc_command set status = 'CANCELLED', completed_at = ?
                where id = ? and status = 'ISSUED' and expires_at > ?
                """)
                .params(Timestamp.from(now), id, Timestamp.from(now))
                .update();
    }

    public void insertEvent(
            UUID commandId, String eventType, String actorId, Instant occurredAt, String metadataJson) {
        jdbc.sql("""
                insert into cc_command_event (command_id, event_type, actor_id, occurred_at, metadata)
                values (?, ?, ?, ?, ?::jsonb)
                """)
                .params(commandId, eventType, actorId, Timestamp.from(occurredAt), metadataJson)
                .update();
    }

    public List<EventRecord> listEvents(UUID commandId) {
        return jdbc.sql("""
                select id, event_type, actor_id, occurred_at, metadata::text as metadata
                from cc_command_event where command_id = ? order by occurred_at, id
                """)
                .param(commandId)
                .query((rs, rowNum) -> new EventRecord(
                        rs.getLong("id"),
                        rs.getString("event_type"),
                        rs.getString("actor_id"),
                        rs.getTimestamp("occurred_at").toInstant(),
                        readMap(rs.getString("metadata"))))
                .list();
    }

    public record EventRecord(long id, String type, String actorId, Instant occurredAt, Map<String, Object> metadata) {}
}
