package com.authority.cc.licensing.infrastructure.persistence;

import com.authority.cc.licensing.domain.License;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class LicenseStore {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private static final String COLUMNS =
            "id, customer_id, instance_id, edition_code, plan, status, issued_at, expires_at, grace_days,"
                    + " license_version, key_id, document, document_hash, created_by, revoked_at, revoked_reason";

    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final RowMapper<License> mapper;

    public LicenseStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
        this.mapper = (rs, rowNum) -> map(rs);
    }

    private License map(ResultSet rs) throws SQLException {
        Map<String, Object> document;
        try {
            document = json.readValue(rs.getString("document"), MAP_TYPE);
        } catch (Exception e) {
            throw new IllegalStateException("Stored license document is unreadable", e);
        }
        return new License(
                rs.getObject("id", UUID.class),
                rs.getObject("customer_id", UUID.class),
                rs.getObject("instance_id", UUID.class),
                rs.getString("edition_code"),
                rs.getString("plan"),
                rs.getString("status"),
                rs.getTimestamp("issued_at").toInstant(),
                rs.getTimestamp("expires_at").toInstant(),
                rs.getInt("grace_days"),
                rs.getInt("license_version"),
                rs.getString("key_id"),
                document,
                rs.getString("document_hash"),
                rs.getObject("created_by", UUID.class),
                instantOrNull(rs, "revoked_at"),
                rs.getString("revoked_reason"));
    }

    private static Instant instantOrNull(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }

    public void insert(License license, String documentJson) {
        jdbc.sql("""
                insert into cc_license
                  (id, customer_id, instance_id, edition_code, plan, status, issued_at, expires_at, grace_days,
                   license_version, key_id, document, document_hash, created_by)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?)
                """)
                .params(
                        license.id(),
                        license.customerId(),
                        license.instanceId(),
                        license.editionCode(),
                        license.plan(),
                        license.status(),
                        Timestamp.from(license.issuedAt()),
                        Timestamp.from(license.expiresAt()),
                        license.graceDays(),
                        license.licenseVersion(),
                        license.keyId(),
                        documentJson,
                        license.documentHash(),
                        license.createdBy())
                .update();
    }

    public Optional<License> findById(UUID id) {
        return jdbc.sql("select " + COLUMNS + " from cc_license where id = ?")
                .param(id)
                .query(mapper)
                .optional();
    }

    public Optional<License> findLatestByInstance(UUID instanceId) {
        return jdbc.sql("select " + COLUMNS + """
                 from cc_license where instance_id = ?
                order by issued_at desc, license_version desc limit 1
                """)
                .param(instanceId)
                .query(mapper)
                .optional();
    }

    public int nextVersion(UUID instanceId) {
        Integer max = jdbc.sql("select coalesce(max(license_version), 0) from cc_license where instance_id = ?")
                .param(instanceId)
                .query(Integer.class)
                .single();
        return max + 1;
    }

    public List<License> list(Instant before, int limit, String editionCode) {
        StringBuilder sql = new StringBuilder("select " + COLUMNS + " from cc_license where 1 = 1");
        List<Object> params = new java.util.ArrayList<>();
        if (editionCode != null) {
            sql.append(" and edition_code = ?");
            params.add(editionCode);
        }
        if (before != null) {
            sql.append(" and issued_at < ?");
            params.add(Timestamp.from(before));
        }
        sql.append(" order by issued_at desc, id desc limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString())
                .params(params)
                .query(mapper)
                .list();
    }

    public int revoke(UUID id, Instant now, String reason) {
        return jdbc.sql("""
                update cc_license set status = 'REVOKED', revoked_at = ?, revoked_reason = ?
                where id = ? and status = 'ISSUED'
                """)
                .params(Timestamp.from(now), reason, id)
                .update();
    }

    public void insertEvent(UUID licenseId, String eventType, String actorId, Instant occurredAt, String metadataJson) {
        jdbc.sql("""
                insert into cc_license_event (license_id, event_type, actor_id, occurred_at, metadata)
                values (?, ?, ?, ?, ?::jsonb)
                """)
                .params(licenseId, eventType, actorId, Timestamp.from(occurredAt), metadataJson)
                .update();
    }

    public List<EventRecord> listEvents(UUID licenseId) {
        return jdbc.sql("""
                select id, event_type, actor_id, occurred_at, metadata::text as metadata
                from cc_license_event where license_id = ? order by occurred_at, id
                """)
                .param(licenseId)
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
