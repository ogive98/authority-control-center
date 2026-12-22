package com.authority.cc.support.infrastructure.persistence;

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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class SupportStore {

    private static final String TICKET_COLUMNS =
            "t.id, t.number, t.customer_id, c.name as customer_name, t.instance_id, i.name as instance_name,"
                    + " t.subject, t.description, t.category, t.priority, t.status, t.assigned_to,"
                    + " o.display_name as assigned_to_name, t.sla_response_due_at, t.sla_resolution_due_at,"
                    + " t.first_response_at, t.resolved_at, t.closed_at, t.resolution_summary, t.satisfaction_score,"
                    + " t.satisfaction_comment, t.satisfaction_at, t.created_at, t.created_by, t.updated_at";
    private static final String TICKET_FROM =
            " from cc_support_ticket t join cc_platform_customer c on c.id = t.customer_id"
                    + " left join cc_managed_instance i on i.id = t.instance_id"
                    + " left join cc_operator o on o.id = t.assigned_to";

    private static final String CONSENT_COLUMNS =
            "g.id, g.ticket_id, g.customer_id, g.instance_id, i.name as instance_name, g.scope, g.reason,"
                    + " g.valid_from, g.valid_until, g.status, g.granted_at, g.granted_by, g.revoked_at, g.revoked_reason";
    private static final String CONSENT_FROM =
            " from cc_support_diagnostic_consent g left join cc_managed_instance i on i.id = g.instance_id";

    private static final String INTERVENTION_COLUMNS =
            "v.id, v.ticket_id, t.number as ticket_number, v.instance_id, i.name as instance_name, v.kind, v.summary,"
                    + " v.report, v.status, v.started_at, v.ended_at, v.created_at, v.created_by, v.completed_at,"
                    + " v.completed_by, v.cancelled_at, v.cancelled_reason";
    private static final String INTERVENTION_FROM =
            " from cc_support_intervention v join cc_support_ticket t on t.id = v.ticket_id"
                    + " left join cc_managed_instance i on i.id = v.instance_id";

    private final JdbcClient jdbc;

    public SupportStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---- Tickets ----

    public String nextTicketNumber(int year) {
        jdbc.sql("select pg_advisory_xact_lock(hashtext('cc_support_ticket_number'))").query().listOfRows();
        String prefix = String.format("SUP-%04d-", year);
        Integer max = jdbc.sql(
                        "select coalesce(max(right(number, 6)::int), 0) from cc_support_ticket where number like ?")
                .param(prefix + "%")
                .query(Integer.class)
                .single();
        return prefix + String.format("%06d", max + 1);
    }

    public void insertTicket(TicketWrite write) {
        jdbc.sql("""
                insert into cc_support_ticket
                  (id, number, customer_id, instance_id, subject, description, category, priority, status,
                   sla_response_due_at, sla_resolution_due_at, created_at, created_by, updated_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, 'OPEN', ?, ?, ?, ?, ?)
                """)
                .params(
                        write.id(),
                        write.number(),
                        write.customerId(),
                        write.instanceId(),
                        write.subject(),
                        write.description(),
                        write.category(),
                        write.priority(),
                        Timestamp.from(write.slaResponseDueAt()),
                        Timestamp.from(write.slaResolutionDueAt()),
                        Timestamp.from(write.createdAt()),
                        write.createdBy(),
                        Timestamp.from(write.createdAt()))
                .update();
    }

    public Optional<TicketRow> findTicketById(UUID id) {
        return jdbc.sql("select " + TICKET_COLUMNS + TICKET_FROM + " where t.id = ?")
                .param(id)
                .query(SupportStore::mapTicket)
                .optional();
    }

    public List<TicketRow> listTickets(
            String status,
            String priority,
            UUID customerId,
            UUID instanceId,
            UUID assignedTo,
            boolean openIncidentsOnly,
            Instant cursorAt,
            UUID cursorId,
            int limit) {
        StringBuilder sql = new StringBuilder("select " + TICKET_COLUMNS + TICKET_FROM + " where 1 = 1");
        List<Object> params = new ArrayList<>();
        if (status != null) {
            sql.append(" and t.status = ?");
            params.add(status);
        }
        if (priority != null) {
            sql.append(" and t.priority = ?");
            params.add(priority);
        }
        if (customerId != null) {
            sql.append(" and t.customer_id = ?");
            params.add(customerId);
        }
        if (instanceId != null) {
            sql.append(" and t.instance_id = ?");
            params.add(instanceId);
        }
        if (assignedTo != null) {
            sql.append(" and t.assigned_to = ?");
            params.add(assignedTo);
        }
        if (openIncidentsOnly) {
            sql.append(" and t.priority in ('P1', 'P2') and t.status not in ('RESOLVED', 'CLOSED')");
        }
        if (cursorAt != null) {
            sql.append(" and (t.created_at, t.id) < (?, ?)");
            params.add(Timestamp.from(cursorAt));
            params.add(cursorId);
        }
        sql.append(" order by t.created_at desc, t.id desc limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString()).params(params).query(SupportStore::mapTicket).list();
    }

    public int assignTicket(UUID id, UUID assignee, Instant at) {
        return jdbc.sql("""
                update cc_support_ticket set assigned_to = ?, updated_at = ?
                where id = ? and status <> 'CLOSED'
                """)
                .params(assignee, Timestamp.from(at), id)
                .update();
    }

    public int changePriority(UUID id, String priority, Instant responseDueAt, Instant resolutionDueAt, Instant at) {
        return jdbc.sql("""
                update cc_support_ticket
                set priority = ?, sla_response_due_at = ?, sla_resolution_due_at = ?, updated_at = ?
                where id = ? and status <> 'CLOSED'
                """)
                .params(priority, Timestamp.from(responseDueAt), Timestamp.from(resolutionDueAt), Timestamp.from(at), id)
                .update();
    }

    public int recordFirstResponse(UUID id, Instant at) {
        return jdbc.sql("""
                update cc_support_ticket set first_response_at = ?, updated_at = ?
                where id = ? and first_response_at is null
                """)
                .params(Timestamp.from(at), Timestamp.from(at), id)
                .update();
    }

    public int touchTicket(UUID id, Instant at) {
        return jdbc.sql("update cc_support_ticket set updated_at = ? where id = ?")
                .params(Timestamp.from(at), id)
                .update();
    }

    public int transitionTicket(
            UUID id,
            String fromStatus,
            String toStatus,
            Instant now,
            Instant resolvedAt,
            String resolutionSummary,
            Instant closedAt) {
        if ("RESOLVED".equals(toStatus)) {
            return jdbc.sql("""
                    update cc_support_ticket
                    set status = 'RESOLVED', resolved_at = ?, resolution_summary = ?, closed_at = null, updated_at = ?
                    where id = ? and status = ?
                    """)
                    .params(Timestamp.from(resolvedAt), resolutionSummary, Timestamp.from(now), id, fromStatus)
                    .update();
        }
        if ("CLOSED".equals(toStatus)) {
            return jdbc.sql("""
                    update cc_support_ticket
                    set status = 'CLOSED', closed_at = ?, updated_at = ?
                    where id = ? and status = ?
                    """)
                    .params(Timestamp.from(closedAt), Timestamp.from(now), id, fromStatus)
                    .update();
        }
        if ("IN_PROGRESS".equals(toStatus) && "RESOLVED".equals(fromStatus)) {
            return jdbc.sql("""
                    update cc_support_ticket
                    set status = 'IN_PROGRESS', resolved_at = null, resolution_summary = null, closed_at = null,
                        updated_at = ?
                    where id = ? and status = ?
                    """)
                    .params(Timestamp.from(now), id, fromStatus)
                    .update();
        }
        return jdbc.sql("update cc_support_ticket set status = ?, updated_at = ? where id = ? and status = ?")
                .params(toStatus, Timestamp.from(now), id, fromStatus)
                .update();
    }

    public int recordSatisfaction(UUID id, int score, String comment, Instant at) {
        return jdbc.sql("""
                update cc_support_ticket
                set satisfaction_score = ?, satisfaction_comment = ?, satisfaction_at = ?, updated_at = ?
                where id = ? and status in ('RESOLVED', 'CLOSED') and satisfaction_score is null
                """)
                .params(score, comment, Timestamp.from(at), Timestamp.from(at), id)
                .update();
    }

    public boolean activeOperatorExists(UUID id) {
        return jdbc.sql("select exists(select 1 from cc_operator where id = ? and status = 'ACTIVE')")
                .param(id)
                .query(Boolean.class)
                .single();
    }

    // ---- Événements ----

    public void insertEvent(EventWrite write) {
        jdbc.sql("""
                insert into cc_support_ticket_event
                  (id, ticket_id, event_type, actor_type, actor_id, body, metadata, occurred_at)
                values (?, ?, ?, ?, ?, ?, ?::jsonb, ?)
                """)
                .params(
                        write.id(),
                        write.ticketId(),
                        write.eventType(),
                        write.actorType(),
                        write.actorId(),
                        write.body(),
                        write.metadataJson(),
                        Timestamp.from(write.occurredAt()))
                .update();
    }

    public List<EventRow> listEvents(UUID ticketId, int limit) {
        return jdbc.sql("""
                select id, ticket_id, event_type, actor_type, actor_id, body, metadata::text as metadata, occurred_at
                from cc_support_ticket_event where ticket_id = ?
                order by occurred_at asc, id asc limit ?
                """)
                .params(ticketId, limit)
                .query(SupportStore::mapEvent)
                .list();
    }

    // ---- Consentements de diagnostic ----

    public void insertConsent(ConsentWrite write) {
        jdbc.sql("""
                insert into cc_support_diagnostic_consent
                  (id, ticket_id, customer_id, instance_id, scope, reason, valid_from, valid_until, status,
                   granted_at, granted_by)
                values (?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?, ?)
                """)
                .params(
                        write.id(),
                        write.ticketId(),
                        write.customerId(),
                        write.instanceId(),
                        write.scope(),
                        write.reason(),
                        Timestamp.from(write.validFrom()),
                        Timestamp.from(write.validUntil()),
                        Timestamp.from(write.grantedAt()),
                        write.grantedBy())
                .update();
    }

    public Optional<ConsentRow> findConsentById(UUID id) {
        return jdbc.sql("select " + CONSENT_COLUMNS + CONSENT_FROM + " where g.id = ?")
                .param(id)
                .query(SupportStore::mapConsent)
                .optional();
    }

    public boolean activeConsentExists(UUID ticketId, UUID instanceId) {
        return jdbc.sql("""
                select exists(select 1 from cc_support_diagnostic_consent
                where ticket_id = ? and instance_id = ? and status = 'ACTIVE')
                """)
                .params(ticketId, instanceId)
                .query(Boolean.class)
                .single();
    }

    public List<ConsentRow> listConsents(UUID ticketId, int limit) {
        return jdbc.sql("select " + CONSENT_COLUMNS + CONSENT_FROM
                        + " where g.ticket_id = ? order by g.granted_at desc, g.id desc limit ?")
                .params(ticketId, limit)
                .query(SupportStore::mapConsent)
                .list();
    }

    public List<ConsentRow> listActiveConsents(UUID ticketId, Instant now) {
        return jdbc.sql("select " + CONSENT_COLUMNS + CONSENT_FROM
                        + " where g.ticket_id = ? and g.status = 'ACTIVE' and g.valid_from <= ? and g.valid_until > ?"
                        + " order by g.granted_at desc, g.id desc")
                .params(ticketId, Timestamp.from(now), Timestamp.from(now))
                .query(SupportStore::mapConsent)
                .list();
    }

    public int revokeConsent(UUID id, Instant at, String reason) {
        return jdbc.sql("""
                update cc_support_diagnostic_consent set status = 'REVOKED', revoked_at = ?, revoked_reason = ?
                where id = ? and status = 'ACTIVE'
                """)
                .params(Timestamp.from(at), reason, id)
                .update();
    }

    // ---- Diagnostic : lecture de la télémétrie et du registre déjà reçus ----

    public List<TelemetryRow> telemetryByInstance(UUID instanceId) {
        return jdbc.sql("""
                select installation_id, app_version, health, components::text as components, metrics::text as metrics,
                       collected_at, received_at, clock_skew_ms
                from cc_installation_telemetry where instance_id = ?
                order by received_at desc, installation_id asc
                """)
                .param(instanceId)
                .query((rs, rowNum) -> new TelemetryRow(
                        rs.getObject("installation_id", UUID.class),
                        rs.getString("app_version"),
                        rs.getString("health"),
                        rs.getString("components"),
                        rs.getString("metrics"),
                        rs.getTimestamp("collected_at").toInstant(),
                        rs.getTimestamp("received_at").toInstant(),
                        rs.getObject("clock_skew_ms", Long.class)))
                .list();
    }

    public List<RegistrySnapshot> registryByInstance(UUID instanceId) {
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
                    row.put("key", rs.getString("component_key"));
                    row.put("version", rs.getString("version"));
                    return row;
                })
                .list();
        Map<UUID, RegistrySnapshot> snapshots = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            UUID installationId = (UUID) row.get("installationId");
            RegistrySnapshot snapshot = snapshots.computeIfAbsent(
                    installationId,
                    id -> new RegistrySnapshot(
                            id,
                            (Instant) row.get("collectedAt"),
                            (Instant) row.get("receivedAt"),
                            new ArrayList<>()));
            if (row.get("key") != null) {
                snapshot.components().add(new ComponentRow((String) row.get("key"), (String) row.get("version")));
            }
        }
        return new ArrayList<>(snapshots.values());
    }

    // ---- Interventions ----

    public void insertIntervention(InterventionWrite write) {
        jdbc.sql("""
                insert into cc_support_intervention
                  (id, ticket_id, instance_id, kind, summary, status, started_at, created_at, created_by)
                values (?, ?, ?, ?, ?, 'PLANNED', ?, ?, ?)
                """)
                .params(
                        write.id(),
                        write.ticketId(),
                        write.instanceId(),
                        write.kind(),
                        write.summary(),
                        Timestamp.from(write.startedAt()),
                        Timestamp.from(write.createdAt()),
                        write.createdBy())
                .update();
    }

    public Optional<InterventionRow> findInterventionById(UUID id) {
        return jdbc.sql("select " + INTERVENTION_COLUMNS + INTERVENTION_FROM + " where v.id = ?")
                .param(id)
                .query(SupportStore::mapIntervention)
                .optional();
    }

    public List<InterventionRow> listInterventionsByTicket(UUID ticketId, int limit) {
        return jdbc.sql("select " + INTERVENTION_COLUMNS + INTERVENTION_FROM
                        + " where v.ticket_id = ? order by v.created_at desc, v.id desc limit ?")
                .params(ticketId, limit)
                .query(SupportStore::mapIntervention)
                .list();
    }

    public List<InterventionRow> listInterventionsByCustomer(UUID customerId, int limit) {
        return jdbc.sql("select " + INTERVENTION_COLUMNS + INTERVENTION_FROM
                        + " where t.customer_id = ? order by v.created_at desc, v.id desc limit ?")
                .params(customerId, limit)
                .query(SupportStore::mapIntervention)
                .list();
    }

    public int completeIntervention(UUID id, String report, Instant endedAt, Instant at, UUID by) {
        return jdbc.sql("""
                update cc_support_intervention
                set status = 'COMPLETED', report = ?, ended_at = ?, completed_at = ?, completed_by = ?
                where id = ? and status = 'PLANNED'
                """)
                .params(report, Timestamp.from(endedAt), Timestamp.from(at), by, id)
                .update();
    }

    public int cancelIntervention(UUID id, Instant at, String reason) {
        return jdbc.sql("""
                update cc_support_intervention
                set status = 'CANCELLED', cancelled_at = ?, cancelled_reason = ?
                where id = ? and status = 'PLANNED'
                """)
                .params(Timestamp.from(at), reason, id)
                .update();
    }

    // ---- Base de connaissance ----

    public void insertArticle(ArticleWrite write) {
        jdbc.sql("""
                insert into cc_support_article (id, slug, title, body, audience, status, created_at, created_by)
                values (?, ?, ?, ?, ?, 'DRAFT', ?, ?)
                """)
                .params(
                        write.id(),
                        write.slug(),
                        write.title(),
                        write.body(),
                        write.audience(),
                        Timestamp.from(write.createdAt()),
                        write.createdBy())
                .update();
    }

    public Optional<ArticleRow> findArticleById(UUID id) {
        return jdbc.sql("""
                select id, slug, title, body, audience, status, created_at, created_by, published_at, withdrawn_at,
                       withdrawn_reason
                from cc_support_article where id = ?
                """)
                .param(id)
                .query(SupportStore::mapArticle)
                .optional();
    }

    public boolean articleSlugExists(String slug) {
        return jdbc.sql("select exists(select 1 from cc_support_article where slug = ?)")
                .param(slug)
                .query(Boolean.class)
                .single();
    }

    public List<ArticleRow> listArticles(
            String audience, String status, Instant cursorAt, UUID cursorId, int limit) {
        StringBuilder sql = new StringBuilder("""
                select id, slug, title, body, audience, status, created_at, created_by, published_at, withdrawn_at,
                       withdrawn_reason
                from cc_support_article where 1 = 1
                """);
        List<Object> params = new ArrayList<>();
        if (audience != null) {
            sql.append(" and audience = ?");
            params.add(audience);
        }
        if (status != null) {
            sql.append(" and status = ?");
            params.add(status);
        }
        if (cursorAt != null) {
            sql.append(" and (created_at, id) < (?, ?)");
            params.add(Timestamp.from(cursorAt));
            params.add(cursorId);
        }
        sql.append(" order by created_at desc, id desc limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString()).params(params).query(SupportStore::mapArticle).list();
    }

    public int publishArticle(UUID id, Instant at) {
        return jdbc.sql("update cc_support_article set status = 'PUBLISHED', published_at = ? where id = ? and status = 'DRAFT'")
                .params(Timestamp.from(at), id)
                .update();
    }

    public int withdrawArticle(UUID id, Instant at, String reason) {
        return jdbc.sql("""
                update cc_support_article
                set status = 'WITHDRAWN', withdrawn_at = ?, withdrawn_reason = ?
                where id = ? and status = 'PUBLISHED'
                """)
                .params(Timestamp.from(at), reason, id)
                .update();
    }

    // ---- Agrégats tableau de bord ----

    public Map<String, Integer> countTicketsByStatus() {
        return groupedCounts("select status as k, count(*) as n from cc_support_ticket group by status");
    }

    public Map<String, Integer> countTicketsByPriority() {
        return groupedCounts("select priority as k, count(*) as n from cc_support_ticket group by priority");
    }

    public Map<String, Integer> countTicketsByCategory() {
        return groupedCounts("select category as k, count(*) as n from cc_support_ticket group by category");
    }

    public long countOpenTickets() {
        return countWhere("select count(*) from cc_support_ticket where status in ('OPEN', 'IN_PROGRESS', 'WAITING_CUSTOMER')");
    }

    public long countUnassignedOpen() {
        return countWhere("""
                select count(*) from cc_support_ticket
                where assigned_to is null and status in ('OPEN', 'IN_PROGRESS', 'WAITING_CUSTOMER')
                """);
    }

    public long countResolvedSince(Instant since) {
        return countWhere("select count(*) from cc_support_ticket where resolved_at is not null and resolved_at >= ?", Timestamp.from(since));
    }

    public long countOpenIncidents() {
        return countWhere("""
                select count(*) from cc_support_ticket
                where priority in ('P1', 'P2') and status not in ('RESOLVED', 'CLOSED')
                """);
    }

    public long countResponseBreached(Instant now) {
        return countWhere("""
                select count(*) from cc_support_ticket
                where (first_response_at is not null and first_response_at > sla_response_due_at)
                   or (first_response_at is null and ? > sla_response_due_at)
                """, Timestamp.from(now));
    }

    public long countResolutionBreached(Instant now) {
        return countWhere("""
                select count(*) from cc_support_ticket
                where (resolved_at is not null and resolved_at > sla_resolution_due_at)
                   or (resolved_at is null and ? > sla_resolution_due_at)
                """, Timestamp.from(now));
    }

    public long countBreached(Instant now) {
        return countWhere("""
                select count(*) from cc_support_ticket
                where (first_response_at is not null and first_response_at > sla_response_due_at)
                   or (first_response_at is null and ? > sla_response_due_at)
                   or (resolved_at is not null and resolved_at > sla_resolution_due_at)
                   or (resolved_at is null and ? > sla_resolution_due_at)
                """, Timestamp.from(now), Timestamp.from(now));
    }

    public Double averageFirstResponseSeconds() {
        return averageOrNull("""
                select avg(extract(epoch from (first_response_at - created_at)))
                from cc_support_ticket where first_response_at is not null
                """);
    }

    public Double averageResolutionSeconds() {
        return averageOrNull("""
                select avg(extract(epoch from (resolved_at - created_at)))
                from cc_support_ticket where resolved_at is not null
                """);
    }

    public long countSatisfactionResponses() {
        return countWhere("select count(*) from cc_support_ticket where satisfaction_score is not null");
    }

    public Double averageSatisfactionScore() {
        return averageOrNull("select avg(satisfaction_score) from cc_support_ticket where satisfaction_score is not null");
    }

    public long countActiveConsents(Instant now) {
        return countWhere("""
                select count(*) from cc_support_diagnostic_consent
                where status = 'ACTIVE' and valid_from <= ? and valid_until > ?
                """, Timestamp.from(now), Timestamp.from(now));
    }

    public long countTotalConsents() {
        return countWhere("select count(*) from cc_support_diagnostic_consent");
    }

    public Map<String, Integer> countInterventionsByStatus() {
        return groupedCounts("select status as k, count(*) as n from cc_support_intervention group by status");
    }

    public Map<String, Integer> countArticlesByStatus() {
        return groupedCounts("select status as k, count(*) as n from cc_support_article group by status");
    }

    public Map<String, Integer> countMonthlyCreated(Instant since) {
        return groupedCounts(
                "select to_char(date_trunc('month', created_at), 'YYYY-MM') as k, count(*) as n"
                        + " from cc_support_ticket where created_at >= ? group by 1",
                Timestamp.from(since));
    }

    public Map<String, Integer> countMonthlyResolved(Instant since) {
        return groupedCounts(
                "select to_char(date_trunc('month', resolved_at), 'YYYY-MM') as k, count(*) as n"
                        + " from cc_support_ticket where resolved_at is not null and resolved_at >= ? group by 1",
                Timestamp.from(since));
    }

    public Map<String, Integer> countMonthlyClosed(Instant since) {
        return groupedCounts(
                "select to_char(date_trunc('month', closed_at), 'YYYY-MM') as k, count(*) as n"
                        + " from cc_support_ticket where closed_at is not null and closed_at >= ? group by 1",
                Timestamp.from(since));
    }

    // ---- Historique client ----

    public long countTicketsByCustomer(UUID customerId) {
        return countWhere("select count(*) from cc_support_ticket where customer_id = ?", customerId);
    }

    public long countOpenTicketsByCustomer(UUID customerId) {
        return countWhere("""
                select count(*) from cc_support_ticket
                where customer_id = ? and status in ('OPEN', 'IN_PROGRESS', 'WAITING_CUSTOMER')
                """, customerId);
    }

    public long countOpenIncidentsByCustomer(UUID customerId) {
        return countWhere("""
                select count(*) from cc_support_ticket
                where customer_id = ? and priority in ('P1', 'P2') and status not in ('RESOLVED', 'CLOSED')
                """, customerId);
    }

    public long countActiveConsentsByCustomer(UUID customerId, Instant now) {
        return countWhere("""
                select count(*) from cc_support_diagnostic_consent
                where customer_id = ? and status = 'ACTIVE' and valid_from <= ? and valid_until > ?
                """, customerId, Timestamp.from(now), Timestamp.from(now));
    }

    public long countSatisfactionByCustomer(UUID customerId) {
        return countWhere(
                "select count(*) from cc_support_ticket where customer_id = ? and satisfaction_score is not null",
                customerId);
    }

    public Double averageSatisfactionByCustomer(UUID customerId) {
        return averageOrNull("""
                select avg(satisfaction_score) from cc_support_ticket
                where customer_id = ? and satisfaction_score is not null
                """, customerId);
    }

    private Double averageOrNull(String sql, Object... params) {
        List<Double> values = jdbc.sql(sql)
                .params(params)
                .query((rs, rowNum) -> {
                    double value = rs.getDouble(1);
                    return rs.wasNull() ? null : value;
                })
                .list();
        return values.isEmpty() ? null : values.get(0);
    }

    private long countWhere(String sql, Object... params) {
        Long count = jdbc.sql(sql).params(params).query(Long.class).single();
        return count == null ? 0 : count;
    }

    private Map<String, Integer> groupedCounts(String sql, Object... params) {
        Map<String, Integer> out = new LinkedHashMap<>();
        jdbc.sql(sql)
                .params(params)
                .query((rs, rowNum) -> {
                    out.put(rs.getString("k"), rs.getInt("n"));
                    return null;
                })
                .list();
        return out;
    }

    // ---- Mappers ----

    private static TicketRow mapTicket(ResultSet rs, int rowNum) throws SQLException {
        int score = rs.getInt("satisfaction_score");
        Integer satisfactionScore = rs.wasNull() ? null : score;
        return new TicketRow(
                rs.getObject("id", UUID.class),
                rs.getString("number"),
                rs.getObject("customer_id", UUID.class),
                rs.getString("customer_name"),
                rs.getObject("instance_id", UUID.class),
                rs.getString("instance_name"),
                rs.getString("subject"),
                rs.getString("description"),
                rs.getString("category"),
                rs.getString("priority"),
                rs.getString("status"),
                rs.getObject("assigned_to", UUID.class),
                rs.getString("assigned_to_name"),
                rs.getTimestamp("sla_response_due_at").toInstant(),
                rs.getTimestamp("sla_resolution_due_at").toInstant(),
                instantOrNull(rs, "first_response_at"),
                instantOrNull(rs, "resolved_at"),
                instantOrNull(rs, "closed_at"),
                rs.getString("resolution_summary"),
                satisfactionScore,
                rs.getString("satisfaction_comment"),
                instantOrNull(rs, "satisfaction_at"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getObject("created_by", UUID.class),
                rs.getTimestamp("updated_at").toInstant());
    }

    private static EventRow mapEvent(ResultSet rs, int rowNum) throws SQLException {
        return new EventRow(
                rs.getObject("id", UUID.class),
                rs.getObject("ticket_id", UUID.class),
                rs.getString("event_type"),
                rs.getString("actor_type"),
                rs.getObject("actor_id", UUID.class),
                rs.getString("body"),
                rs.getString("metadata"),
                rs.getTimestamp("occurred_at").toInstant());
    }

    private static ConsentRow mapConsent(ResultSet rs, int rowNum) throws SQLException {
        return new ConsentRow(
                rs.getObject("id", UUID.class),
                rs.getObject("ticket_id", UUID.class),
                rs.getObject("customer_id", UUID.class),
                rs.getObject("instance_id", UUID.class),
                rs.getString("instance_name"),
                rs.getString("scope"),
                rs.getString("reason"),
                rs.getTimestamp("valid_from").toInstant(),
                rs.getTimestamp("valid_until").toInstant(),
                rs.getString("status"),
                rs.getTimestamp("granted_at").toInstant(),
                rs.getObject("granted_by", UUID.class),
                instantOrNull(rs, "revoked_at"),
                rs.getString("revoked_reason"));
    }

    private static InterventionRow mapIntervention(ResultSet rs, int rowNum) throws SQLException {
        return new InterventionRow(
                rs.getObject("id", UUID.class),
                rs.getObject("ticket_id", UUID.class),
                rs.getString("ticket_number"),
                rs.getObject("instance_id", UUID.class),
                rs.getString("instance_name"),
                rs.getString("kind"),
                rs.getString("summary"),
                rs.getString("report"),
                rs.getString("status"),
                rs.getTimestamp("started_at").toInstant(),
                instantOrNull(rs, "ended_at"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getObject("created_by", UUID.class),
                instantOrNull(rs, "completed_at"),
                rs.getObject("completed_by", UUID.class),
                instantOrNull(rs, "cancelled_at"),
                rs.getString("cancelled_reason"));
    }

    private static ArticleRow mapArticle(ResultSet rs, int rowNum) throws SQLException {
        return new ArticleRow(
                rs.getObject("id", UUID.class),
                rs.getString("slug"),
                rs.getString("title"),
                rs.getString("body"),
                rs.getString("audience"),
                rs.getString("status"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getObject("created_by", UUID.class),
                instantOrNull(rs, "published_at"),
                instantOrNull(rs, "withdrawn_at"),
                rs.getString("withdrawn_reason"));
    }

    private static Instant instantOrNull(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }

    // ---- Lignes ----

    public record TicketRow(
            UUID id,
            String number,
            UUID customerId,
            String customerName,
            UUID instanceId,
            String instanceName,
            String subject,
            String description,
            String category,
            String priority,
            String status,
            UUID assignedTo,
            String assignedToName,
            Instant slaResponseDueAt,
            Instant slaResolutionDueAt,
            Instant firstResponseAt,
            Instant resolvedAt,
            Instant closedAt,
            String resolutionSummary,
            Integer satisfactionScore,
            String satisfactionComment,
            Instant satisfactionAt,
            Instant createdAt,
            UUID createdBy,
            Instant updatedAt) {}

    public record TicketWrite(
            UUID id,
            String number,
            UUID customerId,
            UUID instanceId,
            String subject,
            String description,
            String category,
            String priority,
            Instant slaResponseDueAt,
            Instant slaResolutionDueAt,
            Instant createdAt,
            UUID createdBy) {}

    public record EventRow(
            UUID id,
            UUID ticketId,
            String eventType,
            String actorType,
            UUID actorId,
            String body,
            String metadata,
            Instant occurredAt) {}

    public record EventWrite(
            UUID id,
            UUID ticketId,
            String eventType,
            String actorType,
            UUID actorId,
            String body,
            String metadataJson,
            Instant occurredAt) {}

    public record ConsentRow(
            UUID id,
            UUID ticketId,
            UUID customerId,
            UUID instanceId,
            String instanceName,
            String scope,
            String reason,
            Instant validFrom,
            Instant validUntil,
            String status,
            Instant grantedAt,
            UUID grantedBy,
            Instant revokedAt,
            String revokedReason) {}

    public record ConsentWrite(
            UUID id,
            UUID ticketId,
            UUID customerId,
            UUID instanceId,
            String scope,
            String reason,
            Instant validFrom,
            Instant validUntil,
            Instant grantedAt,
            UUID grantedBy) {}

    public record TelemetryRow(
            UUID installationId,
            String appVersion,
            String health,
            String components,
            String metrics,
            Instant collectedAt,
            Instant receivedAt,
            Long clockSkewMs) {}

    public record ComponentRow(String key, String version) {}

    public record RegistrySnapshot(
            UUID installationId,
            Instant collectedAt,
            Instant receivedAt,
            List<ComponentRow> components) {}

    public record InterventionRow(
            UUID id,
            UUID ticketId,
            String ticketNumber,
            UUID instanceId,
            String instanceName,
            String kind,
            String summary,
            String report,
            String status,
            Instant startedAt,
            Instant endedAt,
            Instant createdAt,
            UUID createdBy,
            Instant completedAt,
            UUID completedBy,
            Instant cancelledAt,
            String cancelledReason) {}

    public record InterventionWrite(
            UUID id,
            UUID ticketId,
            UUID instanceId,
            String kind,
            String summary,
            Instant startedAt,
            Instant createdAt,
            UUID createdBy) {}

    public record ArticleRow(
            UUID id,
            String slug,
            String title,
            String body,
            String audience,
            String status,
            Instant createdAt,
            UUID createdBy,
            Instant publishedAt,
            Instant withdrawnAt,
            String withdrawnReason) {}

    public record ArticleWrite(
            UUID id, String slug, String title, String body, String audience, Instant createdAt, UUID createdBy) {}
}
