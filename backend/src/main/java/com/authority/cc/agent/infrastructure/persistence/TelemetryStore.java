package com.authority.cc.agent.infrastructure.persistence;

import com.authority.cc.agent.domain.TelemetrySnapshot;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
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
public class TelemetryStore {

    private static final TypeReference<List<Map<String, Object>>> LIST_TYPE = new TypeReference<>() {};
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private static final String COLUMNS =
            "installation_id, instance_id, app_version, health, components, metrics, collected_at, received_at, clock_skew_ms";

    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final RowMapper<TelemetrySnapshot> mapper;

    public TelemetryStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
        this.mapper = (rs, rowNum) -> map(rs);
    }

    private TelemetrySnapshot map(ResultSet rs) throws SQLException {
        List<Map<String, Object>> components;
        try {
            components = json.readValue(rs.getString("components"), LIST_TYPE);
        } catch (Exception e) {
            throw new IllegalStateException("Stored telemetry components are unreadable", e);
        }
        Map<String, Object> metrics;
        try {
            metrics = json.readValue(rs.getString("metrics"), MAP_TYPE);
        } catch (Exception e) {
            throw new IllegalStateException("Stored telemetry metrics are unreadable", e);
        }
        return new TelemetrySnapshot(
                rs.getObject("installation_id", UUID.class),
                rs.getObject("instance_id", UUID.class),
                rs.getString("app_version"),
                rs.getString("health"),
                components,
                metrics,
                rs.getTimestamp("collected_at").toInstant(),
                rs.getTimestamp("received_at").toInstant(),
                rs.getObject("clock_skew_ms", Long.class));
    }

    public void upsert(
            UUID installationId,
            UUID instanceId,
            String appVersion,
            String health,
            String componentsJson,
            String metricsJson,
            Instant collectedAt,
            Instant receivedAt,
            Long clockSkewMs) {
        jdbc.sql("""
                insert into cc_installation_telemetry
                  (installation_id, instance_id, app_version, health, components, metrics,
                   collected_at, received_at, clock_skew_ms)
                values (?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?)
                on conflict (installation_id) do update set
                  instance_id = excluded.instance_id,
                  app_version = excluded.app_version,
                  health = excluded.health,
                  components = excluded.components,
                  metrics = excluded.metrics,
                  collected_at = excluded.collected_at,
                  received_at = excluded.received_at,
                  clock_skew_ms = excluded.clock_skew_ms
                """)
                .params(
                        installationId,
                        instanceId,
                        appVersion,
                        health,
                        componentsJson,
                        metricsJson,
                        Timestamp.from(collectedAt),
                        Timestamp.from(receivedAt),
                        clockSkewMs)
                .update();
    }

    public int touchInstallation(
            UUID installationId, String appVersion, String health, Long clockSkewMs, Instant seenAt) {
        return jdbc.sql("""
                update cc_installation
                set app_version = ?, last_health = ?, last_clock_skew_ms = coalesce(?, last_clock_skew_ms), last_seen_at = ?
                where id = ?
                """)
                .params(appVersion, health, clockSkewMs, Timestamp.from(seenAt), installationId)
                .update();
    }

    public Optional<TelemetrySnapshot> findByInstallation(UUID installationId) {
        return jdbc.sql("select " + COLUMNS + " from cc_installation_telemetry where installation_id = ?")
                .param(installationId)
                .query(mapper)
                .optional();
    }

    public List<TelemetrySnapshot> listByInstance(UUID instanceId) {
        return jdbc.sql("select " + COLUMNS
                        + " from cc_installation_telemetry where instance_id = ? order by received_at desc")
                .param(instanceId)
                .query(mapper)
                .list();
    }

    public Map<String, TelemetrySnapshot> mapByInstallation(UUID instanceId) {
        Map<String, TelemetrySnapshot> out = new LinkedHashMap<>();
        for (TelemetrySnapshot snapshot : listByInstance(instanceId)) {
            out.put(snapshot.installationId().toString(), snapshot);
        }
        return out;
    }
}
