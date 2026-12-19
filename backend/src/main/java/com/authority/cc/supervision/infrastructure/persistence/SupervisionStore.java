package com.authority.cc.supervision.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Lectures agrégées de supervision sur les tables existantes (aucune table propre, read model dérivé). */
@Repository
public class SupervisionStore {

    private static final String OP_JOINS = """
            left join cc_managed_instance t_inst on o.target_type = 'INSTANCE' and t_inst.id::text = o.target_id
            left join cc_installation t_ins on o.target_type = 'INSTALLATION' and t_ins.id::text = o.target_id
            left join cc_managed_instance t_ins_i on t_ins_i.id = t_ins.instance_id
            left join cc_command t_cmd on o.target_type = 'COMMAND' and t_cmd.id::text = o.target_id
            left join cc_managed_instance t_cmd_i on t_cmd_i.id = t_cmd.instance_id
            left join cc_license t_lic on o.target_type = 'LICENSE' and t_lic.id::text = o.target_id
            left join cc_entitlement_assignment t_ent on o.target_type = 'ENTITLEMENT' and t_ent.id::text = o.target_id
            left join cc_release_manifest t_rel on o.target_type = 'RELEASE' and t_rel.id::text = o.target_id
            left join cc_billing_plan t_bp on o.target_type = 'BILLING_PLAN' and t_bp.id::text = o.target_id
            left join cc_billing_subscription t_bs on o.target_type = 'BILLING_SUBSCRIPTION' and t_bs.id::text = o.target_id
            left join cc_billing_invoice t_bi on o.target_type = 'BILLING_INVOICE' and t_bi.id::text = o.target_id
            """;

    private static final String OP_EDITION_EXPR = """
            coalesce(case when o.target_type = 'EDITION' then o.target_id end,
                     t_inst.edition_code, t_ins_i.edition_code, t_cmd_i.edition_code,
                     t_lic.edition_code, t_ent.edition_code, t_rel.edition_code,
                     t_bp.edition_code, t_bs.edition_code, t_bi.edition_code)
            """;

    private final JdbcClient jdbc;

    public SupervisionStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<ConnectionRow> connectionRows(String editionCode) {
        StringBuilder sql = new StringBuilder("""
                select i.id as installation_id, i.instance_id, i.status as installation_status,
                       i.app_version as installation_app_version, i.last_health, i.last_clock_skew_ms,
                       i.enrolled_at, i.last_seen_at,
                       m.name as instance_name, m.edition_code, c.name as customer_name,
                       t.app_version as telemetry_app_version, t.health as telemetry_health,
                       t.clock_skew_ms as telemetry_clock_skew_ms, t.received_at as telemetry_received_at,
                       r.received_at as registry_received_at
                from cc_installation i
                join cc_managed_instance m on m.id = i.instance_id
                join cc_platform_customer c on c.id = m.customer_id
                left join cc_installation_telemetry t on t.installation_id = i.id
                left join cc_installation_registry r on r.installation_id = i.id
                where 1 = 1
                """);
        List<Object> params = new ArrayList<>();
        if (editionCode != null) {
            sql.append(" and m.edition_code = ?");
            params.add(editionCode);
        }
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> mapConnection(rs))
                .list();
    }

    private static ConnectionRow mapConnection(ResultSet rs) throws SQLException {
        return new ConnectionRow(
                rs.getObject("installation_id", UUID.class),
                rs.getObject("instance_id", UUID.class),
                rs.getString("installation_status"),
                rs.getString("installation_app_version"),
                rs.getString("last_health"),
                rs.getObject("last_clock_skew_ms", Long.class),
                instant(rs.getTimestamp("enrolled_at")),
                instant(rs.getTimestamp("last_seen_at")),
                rs.getString("instance_name"),
                rs.getString("edition_code"),
                rs.getString("customer_name"),
                rs.getString("telemetry_app_version"),
                rs.getString("telemetry_health"),
                rs.getObject("telemetry_clock_skew_ms", Long.class),
                instant(rs.getTimestamp("telemetry_received_at")),
                instant(rs.getTimestamp("registry_received_at")));
    }

    public Map<String, Integer> commandCountsByStatus(String editionCode) {
        StringBuilder sql = new StringBuilder("""
                select c.status, count(*)::int as total
                from cc_command c
                join cc_managed_instance m on m.id = c.instance_id
                where 1 = 1
                """);
        List<Object> params = new ArrayList<>();
        if (editionCode != null) {
            sql.append(" and m.edition_code = ?");
            params.add(editionCode);
        }
        sql.append(" group by c.status");
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> row : jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> Map.entry(rs.getString("status"), rs.getInt("total")))
                .list()) {
            out.put(row.getKey(), row.getValue());
        }
        return out;
    }

    public Map<String, Integer> commandCountsSince(String editionCode, Instant since) {
        StringBuilder sql = new StringBuilder("""
                select c.status, count(*)::int as total
                from cc_command c
                join cc_managed_instance m on m.id = c.instance_id
                where coalesce(c.completed_at, c.issued_at) >= ?
                """);
        List<Object> params = new ArrayList<>();
        params.add(Timestamp.from(since));
        if (editionCode != null) {
            sql.append(" and m.edition_code = ?");
            params.add(editionCode);
        }
        sql.append(" group by c.status");
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> row : jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> Map.entry(rs.getString("status"), rs.getInt("total")))
                .list()) {
            out.put(row.getKey(), row.getValue());
        }
        return out;
    }

    public CommandLatencies commandLatencies(String editionCode) {
        StringBuilder sql = new StringBuilder("""
                select avg(extract(epoch from (c.delivered_at - c.issued_at)))::double precision as avg_delivery,
                       avg(extract(epoch from (c.completed_at - c.delivered_at)))::double precision as avg_completion
                from cc_command c
                join cc_managed_instance m on m.id = c.instance_id
                where 1 = 1
                """);
        List<Object> params = new ArrayList<>();
        if (editionCode != null) {
            sql.append(" and m.edition_code = ?");
            params.add(editionCode);
        }
        sql.append("""
                 and ((c.delivered_at is not null and c.delivered_at >= c.issued_at)
                   or (c.completed_at is not null and c.delivered_at is not null and c.completed_at >= c.delivered_at))
                 and c.status in ('DELIVERED', 'SUCCEEDED', 'FAILED')
                """);
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> new CommandLatencies(
                        rs.getObject("avg_delivery", Double.class),
                        rs.getObject("avg_completion", Double.class)))
                .optional()
                .orElse(new CommandLatencies(null, null));
    }

    public Map<LocalDate, Integer> commandDailyIssued(String editionCode, Instant since) {
        StringBuilder sql = new StringBuilder("""
                select (c.issued_at at time zone 'UTC')::date as day, count(*)::int as total
                from cc_command c
                join cc_managed_instance m on m.id = c.instance_id
                where c.issued_at >= ?
                """);
        List<Object> params = new ArrayList<>();
        params.add(Timestamp.from(since));
        if (editionCode != null) {
            sql.append(" and m.edition_code = ?");
            params.add(editionCode);
        }
        sql.append(" group by 1");
        Map<LocalDate, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<LocalDate, Integer> row : jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> Map.entry(rs.getObject("day", LocalDate.class), rs.getInt("total")))
                .list()) {
            out.put(row.getKey(), row.getValue());
        }
        return out;
    }

    public List<DailyTerminalRow> commandDailyTerminal(String editionCode, Instant since) {
        StringBuilder sql = new StringBuilder("""
                select (c.completed_at at time zone 'UTC')::date as day, c.status, count(*)::int as total
                from cc_command c
                join cc_managed_instance m on m.id = c.instance_id
                where c.completed_at >= ? and c.status in ('SUCCEEDED', 'FAILED', 'EXPIRED', 'CANCELLED')
                """);
        List<Object> params = new ArrayList<>();
        params.add(Timestamp.from(since));
        if (editionCode != null) {
            sql.append(" and m.edition_code = ?");
            params.add(editionCode);
        }
        sql.append(" group by 1, 2");
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> new DailyTerminalRow(
                        rs.getObject("day", LocalDate.class), rs.getString("status"), rs.getInt("total")))
                .list();
    }

    public List<CommandAlertRow> failedCommandsSince(String editionCode, Instant since, int limit) {
        return commandAlertRows("FAILED", editionCode, since, limit);
    }

    public List<CommandAlertRow> expiredCommandsSince(String editionCode, Instant since, int limit) {
        return commandAlertRows("EXPIRED", editionCode, since, limit);
    }

    private List<CommandAlertRow> commandAlertRows(String status, String editionCode, Instant since, int limit) {
        StringBuilder sql = new StringBuilder("""
                select c.id, c.command_type, c.completed_at, m.name as instance_name
                from cc_command c
                join cc_managed_instance m on m.id = c.instance_id
                where c.status = ? and c.completed_at >= ?
                """);
        List<Object> params = new ArrayList<>();
        params.add(status);
        params.add(Timestamp.from(since));
        if (editionCode != null) {
            sql.append(" and m.edition_code = ?");
            params.add(editionCode);
        }
        sql.append(" order by c.completed_at desc, c.id desc limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> new CommandAlertRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("command_type"),
                        rs.getString("instance_name"),
                        instant(rs.getTimestamp("completed_at"))))
                .list();
    }

    public List<CommandAlertRow> expiringCommands(String editionCode, Instant now, Instant until, int limit) {
        StringBuilder sql = new StringBuilder("""
                select c.id, c.command_type, c.expires_at, m.name as instance_name
                from cc_command c
                join cc_managed_instance m on m.id = c.instance_id
                where c.status in ('ISSUED', 'DELIVERED') and c.expires_at > ? and c.expires_at <= ?
                """);
        List<Object> params = new ArrayList<>();
        params.add(Timestamp.from(now));
        params.add(Timestamp.from(until));
        if (editionCode != null) {
            sql.append(" and m.edition_code = ?");
            params.add(editionCode);
        }
        sql.append(" order by c.expires_at asc, c.id asc limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> new CommandAlertRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("command_type"),
                        rs.getString("instance_name"),
                        instant(rs.getTimestamp("expires_at"))))
                .list();
    }

    public List<OperationRow> operationRows(String editionCode, String operationType, String riskLevel) {
        StringBuilder sql = new StringBuilder("select o.id, o.operation_type, o.target_type, o.target_id,"
                + " o.requested_by, o.requested_at, o.reason, o.risk_level, o.approval_state, o.execution_state,"
                + " o.result_reference, o.correlation_id, o.completed_at, " + OP_EDITION_EXPR
                + " as edition_code from cc_operation o " + OP_JOINS + " where 1 = 1 ");
        List<Object> params = new ArrayList<>();
        if (editionCode != null) {
            sql.append(" and ").append(OP_EDITION_EXPR).append(" = ?");
            params.add(editionCode);
        }
        if (operationType != null) {
            sql.append(" and o.operation_type = ?");
            params.add(operationType);
        }
        if (riskLevel != null) {
            sql.append(" and o.risk_level = ?");
            params.add(riskLevel);
        }
        sql.append(" order by o.requested_at desc, o.id desc");
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> mapOperation(rs))
                .list();
    }

    private static OperationRow mapOperation(ResultSet rs) throws SQLException {
        return new OperationRow(
                rs.getObject("id", UUID.class),
                rs.getString("operation_type"),
                rs.getString("target_type"),
                rs.getString("target_id"),
                rs.getObject("requested_by", UUID.class),
                instant(rs.getTimestamp("requested_at")),
                rs.getString("reason"),
                rs.getString("risk_level"),
                rs.getString("approval_state"),
                rs.getString("execution_state"),
                rs.getString("result_reference"),
                rs.getString("correlation_id"),
                instant(rs.getTimestamp("completed_at")),
                rs.getString("edition_code"));
    }

    public OperationTotals operationTotals(String editionCode, Instant since) {
        StringBuilder sql = new StringBuilder("select count(*)::int as total,"
                + " count(*) filter (where o.requested_at >= ?)::int as recent"
                + " from cc_operation o " + OP_JOINS + " where 1 = 1 ");
        List<Object> params = new ArrayList<>();
        params.add(Timestamp.from(since));
        if (editionCode != null) {
            sql.append(" and ").append(OP_EDITION_EXPR).append(" = ?");
            params.add(editionCode);
        }
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> new OperationTotals(rs.getInt("total"), rs.getInt("recent")))
                .optional()
                .orElse(new OperationTotals(0, 0));
    }

    public Map<String, Integer> operationCountsByRisk(String editionCode) {
        return operationCounts(editionCode, "o.risk_level");
    }

    public Map<String, Integer> operationCountsByType(String editionCode) {
        return operationCounts(editionCode, "o.operation_type");
    }

    private Map<String, Integer> operationCounts(String editionCode, String column) {
        StringBuilder sql = new StringBuilder(
                "select " + column + " as key, count(*)::int as total from cc_operation o " + OP_JOINS + " where 1 = 1 ");
        List<Object> params = new ArrayList<>();
        if (editionCode != null) {
            sql.append(" and ").append(OP_EDITION_EXPR).append(" = ?");
            params.add(editionCode);
        }
        sql.append(" group by ").append(column).append(" order by total desc, key asc");
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> row : jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> Map.entry(rs.getString("key"), rs.getInt("total")))
                .list()) {
            out.put(row.getKey(), row.getValue());
        }
        return out;
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    public record ConnectionRow(
            UUID installationId,
            UUID instanceId,
            String installationStatus,
            String installationAppVersion,
            String lastHealth,
            Long lastClockSkewMs,
            Instant enrolledAt,
            Instant lastSeenAt,
            String instanceName,
            String editionCode,
            String customerName,
            String telemetryAppVersion,
            String telemetryHealth,
            Long telemetryClockSkewMs,
            Instant telemetryReceivedAt,
            Instant registryReceivedAt) {}

    public record CommandLatencies(Double avgDeliverySeconds, Double avgCompletionSeconds) {}

    public record DailyTerminalRow(LocalDate day, String status, int total) {}

    public record CommandAlertRow(UUID id, String commandType, String instanceName, Instant observedAt) {}

    public record OperationRow(
            UUID id,
            String operationType,
            String targetType,
            String targetId,
            UUID requestedBy,
            Instant requestedAt,
            String reason,
            String riskLevel,
            String approvalState,
            String executionState,
            String resultReference,
            String correlationId,
            Instant completedAt,
            String editionCode) {}

    public record OperationTotals(int total, int recent) {}
}
