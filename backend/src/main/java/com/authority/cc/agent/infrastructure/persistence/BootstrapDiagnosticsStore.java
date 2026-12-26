package com.authority.cc.agent.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** Lecture seule des événements d'audit de démarrage runtime (L18, CC-ADR-028). */
@Repository
public class BootstrapDiagnosticsStore {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public BootstrapDiagnosticsStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public List<FleetRow> fleetRows() {
        return jdbc.sql("""
                select i.id as installation_id, i.instance_id, i.status as installation_status,
                       m.name as instance_name, m.edition_code,
                       lp.sequence as last_pull_sequence, lp.occurred_at as last_pull_at,
                       lr.sequence as last_refusal_sequence, lr.occurred_at as last_refusal_at
                from cc_installation i
                join cc_managed_instance m on m.id = i.instance_id
                left join lateral (
                    select e.sequence, e.occurred_at
                    from cc_audit_event e
                    where e.target_type = 'INSTALLATION' and e.target_id = i.id::text
                      and e.action = 'RUNTIME_BOOTSTRAP_PULLED'
                    order by e.sequence desc limit 1
                ) lp on true
                left join lateral (
                    select e.sequence, e.occurred_at
                    from cc_audit_event e
                    where e.target_type = 'INSTALLATION' and e.target_id = i.id::text
                      and e.action in ('RUNTIME_BOOTSTRAP_REFUSED', 'INSTALLATION_AUTH_REJECTED')
                    order by e.sequence desc limit 1
                ) lr on true
                order by i.enrolled_at desc
                """)
                .query((rs, rowNum) -> new FleetRow(
                        rs.getObject("installation_id", UUID.class),
                        rs.getObject("instance_id", UUID.class),
                        rs.getString("instance_name"),
                        rs.getString("edition_code"),
                        rs.getString("installation_status"),
                        rs.getObject("last_pull_sequence", Long.class),
                        instant(rs.getTimestamp("last_pull_at")),
                        rs.getObject("last_refusal_sequence", Long.class),
                        instant(rs.getTimestamp("last_refusal_at"))))
                .list();
    }

    public Optional<EventRow> lastEvent(UUID installationId, List<String> actions) {
        StringBuilder sql = new StringBuilder("""
                select sequence, occurred_at, action, metadata::text as metadata, correlation_id
                from cc_audit_event
                where target_type = 'INSTALLATION' and target_id = ? and action in (
                """);
        List<Object> params = new ArrayList<>();
        params.add(installationId.toString());
        appendActions(sql, actions, params);
        sql.append(") order by sequence desc limit 1");
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> mapEvent(rs))
                .optional();
    }

    public List<EventRow> recentEvents(UUID installationId, List<String> actions, int limit) {
        StringBuilder sql = new StringBuilder("""
                select sequence, occurred_at, action, metadata::text as metadata, correlation_id
                from cc_audit_event
                where target_type = 'INSTALLATION' and target_id = ? and action in (
                """);
        List<Object> params = new ArrayList<>();
        params.add(installationId.toString());
        appendActions(sql, actions, params);
        sql.append(") order by sequence desc limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> mapEvent(rs))
                .list();
    }

    public Counts counts(UUID installationId, Instant since24h) {
        return jdbc.sql("""
                select
                  count(*) filter (where action = 'RUNTIME_BOOTSTRAP_PULLED') as pulled_total,
                  count(*) filter (where action = 'RUNTIME_BOOTSTRAP_REFUSED') as refused_total,
                  count(*) filter (where action = 'INSTALLATION_AUTH_REJECTED') as auth_rejected_total,
                  count(*) filter (where action = 'RUNTIME_BOOTSTRAP_PULLED' and occurred_at >= ?) as pulled_24h,
                  count(*) filter (
                    where action in ('RUNTIME_BOOTSTRAP_REFUSED', 'INSTALLATION_AUTH_REJECTED')
                      and occurred_at >= ?) as refused_24h
                from cc_audit_event
                where target_type = 'INSTALLATION' and target_id = ?
                  and action in ('RUNTIME_BOOTSTRAP_PULLED', 'RUNTIME_BOOTSTRAP_REFUSED', 'INSTALLATION_AUTH_REJECTED')
                """)
                .params(Timestamp.from(since24h), Timestamp.from(since24h), installationId.toString())
                .query((rs, rowNum) -> new Counts(
                        rs.getLong("pulled_total"),
                        rs.getLong("refused_total"),
                        rs.getLong("auth_rejected_total"),
                        rs.getLong("pulled_24h"),
                        rs.getLong("refused_24h")))
                .single();
    }

    private static void appendActions(StringBuilder sql, List<String> actions, List<Object> params) {
        for (int i = 0; i < actions.size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append('?');
            params.add(actions.get(i));
        }
    }

    private EventRow mapEvent(ResultSet rs) throws SQLException {
        Map<String, Object> metadata;
        try {
            metadata = json.readValue(rs.getString("metadata"), MAP_TYPE);
        } catch (Exception e) {
            metadata = Map.of();
        }
        return new EventRow(
                rs.getLong("sequence"),
                instant(rs.getTimestamp("occurred_at")),
                rs.getString("action"),
                metadata,
                rs.getString("correlation_id"));
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    public record FleetRow(
            UUID installationId,
            UUID instanceId,
            String instanceName,
            String editionCode,
            String installationStatus,
            Long lastPullSequence,
            Instant lastPullAt,
            Long lastRefusalSequence,
            Instant lastRefusalAt) {}

    public record EventRow(
            long sequence, Instant occurredAt, String action, Map<String, Object> metadata, String correlationId) {}

    public record Counts(
            long pulledTotal, long refusedTotal, long authRejectedTotal, long pulled24h, long refused24h) {}
}
