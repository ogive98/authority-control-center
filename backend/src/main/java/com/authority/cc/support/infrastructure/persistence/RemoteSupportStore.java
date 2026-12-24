package com.authority.cc.support.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class RemoteSupportStore {

    private static final String SESSION_COLUMNS =
            "s.id, s.ticket_id, t.number as ticket_number, s.customer_id, s.instance_id, i.name as instance_name,"
                    + " s.subscription_id, p.code as plan_code, p.name as plan_name, s.consent_id, s.status,"
                    + " s.reason, s.opened_at, s.opened_by, s.expires_at, s.ended_at, s.ended_by, s.ended_reason";
    private static final String SESSION_FROM =
            " from cc_support_remote_session s"
                    + " join cc_support_ticket t on t.id = s.ticket_id"
                    + " left join cc_managed_instance i on i.id = s.instance_id"
                    + " join cc_billing_subscription sub on sub.id = s.subscription_id"
                    + " join cc_billing_plan p on p.id = sub.plan_id";

    private final JdbcClient jdbc;

    public RemoteSupportStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insertSession(SessionWrite write) {
        jdbc.sql("""
                insert into cc_support_remote_session
                  (id, ticket_id, customer_id, instance_id, subscription_id, consent_id, status, reason,
                   opened_at, opened_by, expires_at)
                values (?, ?, ?, ?, ?, ?, 'ACTIVE', ?, ?, ?, ?)
                """)
                .params(
                        write.id(),
                        write.ticketId(),
                        write.customerId(),
                        write.instanceId(),
                        write.subscriptionId(),
                        write.consentId(),
                        write.reason(),
                        Timestamp.from(write.openedAt()),
                        write.openedBy(),
                        Timestamp.from(write.expiresAt()))
                .update();
    }

    public Optional<SessionRow> findSessionById(UUID id) {
        return jdbc.sql("select " + SESSION_COLUMNS + SESSION_FROM + " where s.id = ?")
                .param(id)
                .query(RemoteSupportStore::mapSession)
                .optional();
    }

    public List<SessionRow> listSessionsByTicket(UUID ticketId, int limit) {
        return jdbc.sql("select " + SESSION_COLUMNS + SESSION_FROM
                        + " where s.ticket_id = ? order by s.opened_at desc, s.id desc limit ?")
                .params(ticketId, limit)
                .query(RemoteSupportStore::mapSession)
                .list();
    }

    public Optional<SessionRow> findActiveSession(UUID ticketId, UUID instanceId, Instant now) {
        return jdbc.sql("select " + SESSION_COLUMNS + SESSION_FROM
                        + " where s.ticket_id = ? and s.instance_id = ? and s.status = 'ACTIVE' and s.expires_at > ?"
                        + " order by s.opened_at desc, s.id desc limit 1")
                .params(ticketId, instanceId, Timestamp.from(now))
                .query(RemoteSupportStore::mapSession)
                .optional();
    }

    public List<SessionRow> activeSessionsByTicket(UUID ticketId) {
        return jdbc.sql("select " + SESSION_COLUMNS + SESSION_FROM
                        + " where s.ticket_id = ? and s.status = 'ACTIVE' order by s.opened_at desc, s.id desc")
                .param(ticketId)
                .query(RemoteSupportStore::mapSession)
                .list();
    }

    public List<SessionRow> activeSessionsByConsent(UUID consentId) {
        return jdbc.sql("select " + SESSION_COLUMNS + SESSION_FROM
                        + " where s.consent_id = ? and s.status = 'ACTIVE' order by s.opened_at desc, s.id desc")
                .param(consentId)
                .query(RemoteSupportStore::mapSession)
                .list();
    }

    public int expireSession(UUID id, Instant at, String reason) {
        return jdbc.sql("""
                update cc_support_remote_session
                set status = 'EXPIRED', ended_at = ?, ended_reason = ?
                where id = ? and status = 'ACTIVE'
                """)
                .params(Timestamp.from(at), reason, id)
                .update();
    }

    public int closeSession(UUID id, String status, Instant at, UUID by, String reason) {
        return jdbc.sql("""
                update cc_support_remote_session
                set status = ?, ended_at = ?, ended_by = ?, ended_reason = ?
                where id = ? and status = 'ACTIVE'
                """)
                .params(status, Timestamp.from(at), by, reason, id)
                .update();
    }

    public void insertAction(ActionWrite write) {
        jdbc.sql("""
                insert into cc_support_remote_action
                  (id, session_id, action_type, parameters, command_id, outcome, denial_code, actor_id,
                   idempotency_key, occurred_at)
                values (?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?)
                """)
                .params(
                        write.id(),
                        write.sessionId(),
                        write.actionType(),
                        write.parametersJson(),
                        write.commandId(),
                        write.outcome(),
                        write.denialCode(),
                        write.actorId(),
                        write.idempotencyKey(),
                        Timestamp.from(write.occurredAt()))
                .update();
    }

    public Optional<ActionRow> findActionById(UUID id) {
        return jdbc.sql("""
                select id, session_id, action_type, parameters::text as parameters, command_id, outcome,
                       denial_code, actor_id, idempotency_key, occurred_at
                from cc_support_remote_action where id = ?
                """)
                .param(id)
                .query(RemoteSupportStore::mapAction)
                .optional();
    }

    public List<ActionRow> listActions(UUID sessionId, int limit) {
        return jdbc.sql("""
                select id, session_id, action_type, parameters::text as parameters, command_id, outcome,
                       denial_code, actor_id, idempotency_key, occurred_at
                from cc_support_remote_action where session_id = ?
                order by occurred_at desc, id desc limit ?
                """)
                .params(sessionId, limit)
                .query(RemoteSupportStore::mapAction)
                .list();
    }

    /** Abonnement ACTIF du client dont la période couvre le jour courant. */
    public Optional<SubscriptionRef> activeSubscription(UUID customerId, LocalDate today) {
        return jdbc.sql("""
                select s.id, s.edition_code, p.code as plan_code, p.name as plan_name
                from cc_billing_subscription s join cc_billing_plan p on p.id = s.plan_id
                where s.customer_id = ? and s.status = 'ACTIVE'
                  and s.starts_on <= ? and (s.ends_on is null or s.ends_on >= ?)
                order by s.created_at desc, s.id desc limit 1
                """)
                .params(customerId, today, today)
                .query((rs, rowNum) -> new SubscriptionRef(
                        rs.getObject("id", UUID.class),
                        rs.getString("edition_code"),
                        rs.getString("plan_code"),
                        rs.getString("plan_name")))
                .optional();
    }

    private static SessionRow mapSession(ResultSet rs, int rowNum) throws SQLException {
        Timestamp endedAt = rs.getTimestamp("ended_at");
        return new SessionRow(
                rs.getObject("id", UUID.class),
                rs.getObject("ticket_id", UUID.class),
                rs.getString("ticket_number"),
                rs.getObject("customer_id", UUID.class),
                rs.getObject("instance_id", UUID.class),
                rs.getString("instance_name"),
                rs.getObject("subscription_id", UUID.class),
                rs.getString("plan_code"),
                rs.getString("plan_name"),
                rs.getObject("consent_id", UUID.class),
                rs.getString("status"),
                rs.getString("reason"),
                rs.getTimestamp("opened_at").toInstant(),
                rs.getObject("opened_by", UUID.class),
                rs.getTimestamp("expires_at").toInstant(),
                endedAt == null ? null : endedAt.toInstant(),
                rs.getObject("ended_by", UUID.class),
                rs.getString("ended_reason"));
    }

    private static ActionRow mapAction(ResultSet rs, int rowNum) throws SQLException {
        return new ActionRow(
                rs.getObject("id", UUID.class),
                rs.getObject("session_id", UUID.class),
                rs.getString("action_type"),
                rs.getString("parameters"),
                rs.getObject("command_id", UUID.class),
                rs.getString("outcome"),
                rs.getString("denial_code"),
                rs.getObject("actor_id", UUID.class),
                rs.getString("idempotency_key"),
                rs.getTimestamp("occurred_at").toInstant());
    }

    public record SubscriptionRef(UUID id, String editionCode, String planCode, String planName) {}

    public record SessionWrite(
            UUID id,
            UUID ticketId,
            UUID customerId,
            UUID instanceId,
            UUID subscriptionId,
            UUID consentId,
            String reason,
            Instant openedAt,
            UUID openedBy,
            Instant expiresAt) {}

    public record SessionRow(
            UUID id,
            UUID ticketId,
            String ticketNumber,
            UUID customerId,
            UUID instanceId,
            String instanceName,
            UUID subscriptionId,
            String planCode,
            String planName,
            UUID consentId,
            String status,
            String reason,
            Instant openedAt,
            UUID openedBy,
            Instant expiresAt,
            Instant endedAt,
            UUID endedBy,
            String endedReason) {}

    public record ActionWrite(
            UUID id,
            UUID sessionId,
            String actionType,
            String parametersJson,
            UUID commandId,
            String outcome,
            String denialCode,
            UUID actorId,
            String idempotencyKey,
            Instant occurredAt) {}

    public record ActionRow(
            UUID id,
            UUID sessionId,
            String actionType,
            String parameters,
            UUID commandId,
            String outcome,
            String denialCode,
            UUID actorId,
            String idempotencyKey,
            Instant occurredAt) {}
}
