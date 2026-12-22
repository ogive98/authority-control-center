package com.authority.cc.registry.infrastructure.persistence;

import com.authority.cc.registry.domain.RegistryPayloads.Component;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class RegistryStore {

    private static final String GOVERNANCE_COLUMNS = "component_key, lifecycle, note, updated_at, updated_by";

    private final JdbcClient jdbc;

    public RegistryStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void replaceSnapshot(
            UUID installationId,
            UUID instanceId,
            Instant collectedAt,
            Instant receivedAt,
            List<Component> components) {
        jdbc.sql("""
                insert into cc_installation_registry (installation_id, instance_id, collected_at, received_at)
                values (?, ?, ?, ?)
                on conflict (installation_id) do update set
                  instance_id = excluded.instance_id,
                  collected_at = excluded.collected_at,
                  received_at = excluded.received_at
                """)
                .params(
                        installationId,
                        instanceId,
                        Timestamp.from(collectedAt),
                        Timestamp.from(receivedAt))
                .update();
        jdbc.sql("delete from cc_installation_component where installation_id = ?")
                .param(installationId)
                .update();
        for (Component component : components) {
            jdbc.sql("""
                    insert into cc_installation_component (installation_id, component_key, version)
                    values (?, ?, ?)
                    """)
                    .params(installationId, component.key(), component.version())
                    .update();
        }
    }

    public Map<String, Snapshot> snapshotsByInstance(UUID instanceId) {
        List<Map<String, Object>> rows = jdbc.sql("""
                select r.installation_id, r.collected_at, r.received_at, c.component_key, c.version
                from cc_installation_registry r
                left join cc_installation_component c on c.installation_id = r.installation_id
                where r.instance_id = ?
                order by r.installation_id, c.component_key
                """)
                .param(instanceId)
                .query((rs, rowNum) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("installationId", rs.getObject("installation_id", UUID.class));
                    row.put("collectedAt", rs.getTimestamp("collected_at").toInstant());
                    row.put("receivedAt", rs.getTimestamp("received_at").toInstant());
                    String key = rs.getString("component_key");
                    String version = rs.getString("version");
                    if (key != null) {
                        row.put("key", key);
                        row.put("version", version);
                    }
                    return row;
                })
                .list();
        Map<String, Snapshot> out = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            UUID installationId = (UUID) row.get("installationId");
            Snapshot snapshot = out.computeIfAbsent(
                    installationId.toString(),
                    id -> new Snapshot(
                            installationId,
                            (Instant) row.get("collectedAt"),
                            (Instant) row.get("receivedAt"),
                            new ArrayList<>()));
            if (row.containsKey("key")) {
                snapshot.components().add(new Component((String) row.get("key"), (String) row.get("version")));
            }
        }
        return out;
    }

    public List<String> aggregatedKeys(
            String editionCode, UUID instanceId, String afterKey, int limit) {
        StringBuilder sql = new StringBuilder("""
                select distinct c.component_key
                from cc_installation_component c
                join cc_installation_registry r on r.installation_id = c.installation_id
                join cc_installation i on i.id = r.installation_id
                join cc_managed_instance m on m.id = r.instance_id
                where i.status = 'ACTIVE'
                """);
        List<Object> params = new ArrayList<>();
        if (editionCode != null) {
            sql.append(" and m.edition_code = ?");
            params.add(editionCode);
        }
        if (instanceId != null) {
            sql.append(" and r.instance_id = ?");
            params.add(instanceId);
        }
        if (afterKey != null) {
            sql.append(" and c.component_key > ?");
            params.add(afterKey);
        }
        sql.append(" order by c.component_key limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> rs.getString("component_key"))
                .list();
    }

    public List<AggregateRow> aggregate(String editionCode, UUID instanceId, List<String> keys) {
        if (keys.isEmpty()) {
            return List.of();
        }
        StringBuilder placeholders = new StringBuilder();
        for (int i = 0; i < keys.size(); i++) {
            if (i > 0) {
                placeholders.append(", ");
            }
            placeholders.append("?");
        }
        StringBuilder sql = new StringBuilder("""
                select c.component_key, c.version, count(*)::int as installations, max(r.received_at) as last_received_at
                from cc_installation_component c
                join cc_installation_registry r on r.installation_id = c.installation_id
                join cc_installation i on i.id = r.installation_id
                join cc_managed_instance m on m.id = r.instance_id
                where i.status = 'ACTIVE' and c.component_key in ("""
                + placeholders + ")");
        List<Object> params = new ArrayList<>(keys);
        if (editionCode != null) {
            sql.append(" and m.edition_code = ?");
            params.add(editionCode);
        }
        if (instanceId != null) {
            sql.append(" and r.instance_id = ?");
            params.add(instanceId);
        }
        sql.append(" group by c.component_key, c.version order by c.component_key, c.version");
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> new AggregateRow(
                        rs.getString("component_key"),
                        rs.getString("version"),
                        rs.getInt("installations"),
                        rs.getTimestamp("last_received_at").toInstant()))
                .list();
    }

    public Optional<GovernanceRecord> findGovernance(String key) {
        return jdbc.sql("select " + GOVERNANCE_COLUMNS + " from cc_component_governance where component_key = ?")
                .param(key)
                .query((rs, rowNum) -> mapGovernance(rs))
                .optional();
    }

    public Map<String, GovernanceRecord> allGovernance() {
        Map<String, GovernanceRecord> out = new LinkedHashMap<>();
        for (GovernanceRecord record : jdbc.sql("select " + GOVERNANCE_COLUMNS + " from cc_component_governance")
                .query((rs, rowNum) -> mapGovernance(rs))
                .list()) {
            out.put(record.key(), record);
        }
        return out;
    }

    public void upsertGovernance(String key, String lifecycle, String note, Instant updatedAt, UUID updatedBy) {
        jdbc.sql("""
                insert into cc_component_governance (component_key, lifecycle, note, updated_at, updated_by)
                values (?, ?, ?, ?, ?)
                on conflict (component_key) do update set
                  lifecycle = excluded.lifecycle,
                  note = excluded.note,
                  updated_at = excluded.updated_at,
                  updated_by = excluded.updated_by
                """)
                .params(key, lifecycle, note, Timestamp.from(updatedAt), updatedBy)
                .update();
    }

    private static GovernanceRecord mapGovernance(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new GovernanceRecord(
                rs.getString("component_key"),
                rs.getString("lifecycle"),
                rs.getString("note"),
                rs.getTimestamp("updated_at").toInstant(),
                rs.getObject("updated_by", UUID.class));
    }

    public record Snapshot(UUID installationId, Instant collectedAt, Instant receivedAt, List<Component> components) {}

    public record AggregateRow(String key, String version, int installations, Instant lastReceivedAt) {}

    public record GovernanceRecord(String key, String lifecycle, String note, Instant updatedAt, UUID updatedBy) {}
}
