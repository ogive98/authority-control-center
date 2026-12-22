package com.authority.cc.releases.infrastructure.persistence;

import com.authority.cc.releases.domain.ReleaseManifest;
import com.authority.cc.releases.domain.ReleaseManifests.Artifact;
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
public class ReleaseStore {

    private static final TypeReference<List<Artifact>> ARTIFACTS_TYPE = new TypeReference<>() {};
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private static final String COLUMNS =
            "id, operation_id, edition_code, version, channel, min_supported_version, notes, artifacts,"
                    + " manifest_version, key_id, document, document_hash, status, published_at, published_by,"
                    + " revoked_at, revoked_reason";

    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final RowMapper<ReleaseManifest> mapper;

    public ReleaseStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
        this.mapper = (rs, rowNum) -> map(rs);
    }

    private ReleaseManifest map(ResultSet rs) throws SQLException {
        List<Artifact> artifacts;
        try {
            artifacts = json.readValue(rs.getString("artifacts"), ARTIFACTS_TYPE);
        } catch (Exception e) {
            throw new IllegalStateException("Stored release artifacts are unreadable", e);
        }
        Map<String, Object> document;
        try {
            document = json.readValue(rs.getString("document"), MAP_TYPE);
        } catch (Exception e) {
            throw new IllegalStateException("Stored release document is unreadable", e);
        }
        return new ReleaseManifest(
                rs.getObject("id", UUID.class),
                rs.getObject("operation_id", UUID.class),
                rs.getString("edition_code"),
                rs.getString("version"),
                rs.getString("channel"),
                rs.getString("min_supported_version"),
                rs.getString("notes"),
                artifacts,
                rs.getInt("manifest_version"),
                rs.getString("key_id"),
                document,
                rs.getString("document_hash"),
                rs.getString("status"),
                rs.getTimestamp("published_at").toInstant(),
                rs.getObject("published_by", UUID.class),
                instantOrNull(rs, "revoked_at"),
                rs.getString("revoked_reason"));
    }

    private static Instant instantOrNull(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }

    public void insert(ReleaseManifest m, String artifactsJson, String documentJson) {
        jdbc.sql("""
                insert into cc_release_manifest
                  (id, operation_id, edition_code, version, channel, min_supported_version, notes,
                   artifacts, manifest_version, key_id, document, document_hash, status,
                   published_at, published_by)
                values (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?::jsonb, ?, ?, ?, ?)
                """)
                .params(
                        m.id(),
                        m.operationId(),
                        m.editionCode(),
                        m.version(),
                        m.channel(),
                        m.minSupportedVersion(),
                        m.notes(),
                        artifactsJson,
                        m.manifestVersion(),
                        m.keyId(),
                        documentJson,
                        m.documentHash(),
                        m.status(),
                        Timestamp.from(m.publishedAt()),
                        m.publishedBy())
                .update();
    }

    public Optional<ReleaseManifest> findById(UUID id) {
        return jdbc.sql("select " + COLUMNS + " from cc_release_manifest where id = ?")
                .param(id)
                .query(mapper)
                .optional();
    }

    public boolean existsByScope(String editionCode, String version, String channel) {
        return jdbc.sql("""
                select exists(
                  select 1 from cc_release_manifest
                  where coalesce(edition_code, '*') = ? and version = ? and channel = ?
                )
                """)
                .params(editionCode == null ? "*" : editionCode, version, channel)
                .query((rs, rowNum) -> rs.getBoolean(1))
                .single();
    }

    public List<ReleaseManifest> list(
            Instant before,
            int limit,
            String editionCode,
            String version,
            String channel,
            String status) {
        StringBuilder sql = new StringBuilder("select " + COLUMNS + " from cc_release_manifest where 1 = 1");
        List<Object> params = new ArrayList<>();
        if (editionCode != null) {
            sql.append(" and (edition_code = ? or edition_code is null)");
            params.add(editionCode);
        }
        if (version != null) {
            sql.append(" and version = ?");
            params.add(version);
        }
        if (channel != null) {
            sql.append(" and channel = ?");
            params.add(channel);
        }
        if (status != null) {
            sql.append(" and status = ?");
            params.add(status);
        }
        if (before != null) {
            sql.append(" and published_at < ?");
            params.add(Timestamp.from(before));
        }
        sql.append(" order by published_at desc, id desc limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString()).params(params).query(mapper).list();
    }

    public int revoke(UUID id, Instant revokedAt, String reason) {
        return jdbc.sql("""
                update cc_release_manifest
                set status = 'REVOKED', revoked_at = ?, revoked_reason = ?
                where id = ? and status = 'PUBLISHED'
                """)
                .params(Timestamp.from(revokedAt), reason, id)
                .update();
    }

    public Optional<ReleaseManifest> latestApplicable(String editionCode, String channel) {
        return jdbc.sql("select " + COLUMNS + """
                 from cc_release_manifest
                where status = 'PUBLISHED' and channel = ? and (edition_code = ? or edition_code is null)
                order by published_at desc, id desc
                limit 1
                """)
                .params(channel, editionCode)
                .query(mapper)
                .optional();
    }

    public void insertEvent(UUID manifestId, String type, String actorId, Instant occurredAt, String metadataJson) {
        jdbc.sql("""
                insert into cc_release_event (manifest_id, event_type, actor_id, occurred_at, metadata)
                values (?, ?, ?, ?, ?::jsonb)
                """)
                .params(manifestId, type, actorId, Timestamp.from(occurredAt), metadataJson)
                .update();
    }

    public List<EventRecord> listEvents(UUID manifestId) {
        return jdbc.sql("""
                select id, event_type, actor_id, occurred_at, metadata
                from cc_release_event
                where manifest_id = ?
                order by occurred_at, id
                """)
                .param(manifestId)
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
            throw new IllegalStateException("Stored release event metadata is unreadable", e);
        }
    }

    public record EventRecord(long id, String type, String actorId, Instant occurredAt, Map<String, Object> metadata) {}
}
