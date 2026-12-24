package com.authority.cc.alerts.infrastructure.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class AlertStore {

    private static final String COLUMNS =
            "id, channel, alert_code, severity, dedupe_key, attempt, status, http_status, error, duration_ms, created_at";

    private final JdbcClient jdbc;

    public AlertStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(DeliveryRow row) {
        jdbc.sql("""
                insert into cc_alert_delivery
                  (id, channel, alert_code, severity, dedupe_key, attempt, status, http_status, error, duration_ms,
                   created_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)
                .params(
                        row.id(),
                        row.channel(),
                        row.alertCode(),
                        row.severity(),
                        row.dedupeKey(),
                        row.attempt(),
                        row.status(),
                        row.httpStatus(),
                        row.error(),
                        row.durationMs(),
                        Timestamp.from(row.createdAt()))
                .update();
    }

    public Optional<DeliveryRow> findById(UUID id) {
        return jdbc.sql("select " + COLUMNS + " from cc_alert_delivery where id = ?")
                .param(id)
                .query(AlertStore::map)
                .optional();
    }

    public Optional<DeliveryRow> latestForChannel(String dedupeKey, String channel) {
        return jdbc.sql("select " + COLUMNS
                        + " from cc_alert_delivery where dedupe_key = ? and channel = ?"
                        + " order by created_at desc, attempt desc limit 1")
                .params(dedupeKey, channel)
                .query(AlertStore::map)
                .optional();
    }

    public List<DeliveryRow> list(int limit) {
        return jdbc.sql("select " + COLUMNS + " from cc_alert_delivery order by created_at desc, id desc limit ?")
                .param(limit)
                .query(AlertStore::map)
                .list();
    }

    private static DeliveryRow map(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new DeliveryRow(
                rs.getObject("id", UUID.class),
                rs.getString("channel"),
                rs.getString("alert_code"),
                rs.getString("severity"),
                rs.getString("dedupe_key"),
                rs.getInt("attempt"),
                rs.getString("status"),
                rs.getObject("http_status", Integer.class),
                rs.getString("error"),
                rs.getInt("duration_ms"),
                rs.getTimestamp("created_at").toInstant());
    }

    public record DeliveryRow(
            UUID id,
            String channel,
            String alertCode,
            String severity,
            String dedupeKey,
            int attempt,
            String status,
            Integer httpStatus,
            String error,
            int durationMs,
            Instant createdAt) {}
}
