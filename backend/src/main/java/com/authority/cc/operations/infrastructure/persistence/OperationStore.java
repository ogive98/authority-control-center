package com.authority.cc.operations.infrastructure.persistence;

import com.authority.cc.operations.domain.Operation;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class OperationStore {

    private static final String COLUMNS =
            "id, operation_type, target_type, target_id, requested_by, requested_at, reason, risk_level,"
                    + " approval_state, execution_state, idempotency_key, result_reference, correlation_id, completed_at,"
                    + " decided_by, decided_at, decision_reason, expires_at, payload_hash, payload_summary::text as payload_summary";

    private static final RowMapper<Operation> MAPPER = (rs, rowNum) -> new Operation(
            rs.getObject("id", UUID.class),
            rs.getString("operation_type"),
            rs.getString("target_type"),
            rs.getString("target_id"),
            rs.getObject("requested_by", UUID.class),
            rs.getTimestamp("requested_at").toInstant(),
            rs.getString("reason"),
            rs.getString("risk_level"),
            rs.getString("approval_state"),
            rs.getString("execution_state"),
            rs.getString("idempotency_key"),
            rs.getString("result_reference"),
            rs.getString("correlation_id"),
            rs.getTimestamp("completed_at") == null ? null : rs.getTimestamp("completed_at").toInstant(),
            rs.getObject("decided_by", UUID.class),
            rs.getTimestamp("decided_at") == null ? null : rs.getTimestamp("decided_at").toInstant(),
            rs.getString("decision_reason"),
            rs.getTimestamp("expires_at") == null ? null : rs.getTimestamp("expires_at").toInstant(),
            rs.getString("payload_hash"),
            rs.getString("payload_summary"));

    private final JdbcClient jdbc;

    public OperationStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(Operation op) {
        jdbc.sql("""
                insert into cc_operation
                  (id, operation_type, target_type, target_id, requested_by, requested_at, reason, risk_level,
                   approval_state, execution_state, idempotency_key, result_reference, correlation_id, completed_at,
                   decided_by, decided_at, decision_reason, expires_at, payload_hash, payload_summary)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb))
                """)
                .params(
                        op.id(),
                        op.operationType(),
                        op.targetType(),
                        op.targetId(),
                        op.requestedBy(),
                        Timestamp.from(op.requestedAt()),
                        op.reason(),
                        op.riskLevel(),
                        op.approvalState(),
                        op.executionState(),
                        op.idempotencyKey(),
                        op.resultReference(),
                        op.correlationId(),
                        op.completedAt() == null ? null : Timestamp.from(op.completedAt()),
                        op.decidedBy(),
                        op.decidedAt() == null ? null : Timestamp.from(op.decidedAt()),
                        op.decisionReason(),
                        op.expiresAt() == null ? null : Timestamp.from(op.expiresAt()),
                        op.payloadHash(),
                        op.payloadSummary())
                .update();
    }

    public Optional<Operation> findById(UUID id) {
        return jdbc.sql("select " + COLUMNS + " from cc_operation where id = ?")
                .param(id)
                .query(MAPPER)
                .optional();
    }

    public Optional<Operation> findByIdempotencyKey(String key) {
        return jdbc.sql("select " + COLUMNS + " from cc_operation where idempotency_key = ?")
                .param(key)
                .query(MAPPER)
                .optional();
    }

    public List<Operation> listApprovals(String approvalState, UUID cursorId, int limit) {
        if (cursorId == null) {
            return jdbc.sql("select " + COLUMNS + """
                     from cc_operation
                    where approval_state = ? and completed_at is null
                    order by requested_at desc, id desc
                    limit ?
                    """)
                    .params(approvalState, limit)
                    .query(MAPPER)
                    .list();
        }
        return jdbc.sql("select " + COLUMNS + """
                 from cc_operation
                where approval_state = ? and completed_at is null
                  and (requested_at, id) < (select requested_at, id from cc_operation where id = ?)
                order by requested_at desc, id desc
                limit ?
                """)
                .params(approvalState, cursorId, limit)
                .query(MAPPER)
                .list();
    }

    public int approve(UUID id, UUID decidedBy, String decisionReason, Instant now) {
        return jdbc.sql("""
                        update cc_operation
                        set approval_state = 'APPROVED', execution_state = 'APPROVED',
                            decided_by = ?, decided_at = ?, decision_reason = ?
                        where id = ? and approval_state = 'PENDING_APPROVAL' and completed_at is null
                          and (expires_at is null or expires_at > ?)
                        """)
                .params(decidedBy, Timestamp.from(now), decisionReason, id, Timestamp.from(now))
                .update();
    }

    public int reject(UUID id, UUID decidedBy, String decisionReason, Instant now) {
        return jdbc.sql("""
                        update cc_operation
                        set approval_state = 'REJECTED', execution_state = 'CANCELLED',
                            decided_by = ?, decided_at = ?, decision_reason = ?, completed_at = ?
                        where id = ? and approval_state = 'PENDING_APPROVAL' and completed_at is null
                        """)
                .params(decidedBy, Timestamp.from(now), decisionReason, Timestamp.from(now), id)
                .update();
    }

    public int cancel(UUID id, UUID requestedBy, Instant now) {
        return jdbc.sql("""
                        update cc_operation
                        set approval_state = 'CANCELLED', execution_state = 'CANCELLED', completed_at = ?
                        where id = ? and requested_by = ? and approval_state = 'PENDING_APPROVAL' and completed_at is null
                        """)
                .params(Timestamp.from(now), id, requestedBy)
                .update();
    }

    public int expire(UUID id, Instant now) {
        return jdbc.sql("""
                        update cc_operation
                        set approval_state = 'EXPIRED', execution_state = 'EXPIRED', completed_at = ?
                        where id = ? and completed_at is null
                          and approval_state in ('PENDING_APPROVAL', 'APPROVED')
                          and expires_at is not null and expires_at <= ?
                        """)
                .params(Timestamp.from(now), id, Timestamp.from(now))
                .update();
    }

    public int complete(UUID id, String resultReference, String targetId, Instant now) {
        return jdbc.sql("""
                        update cc_operation
                        set execution_state = 'SUCCEEDED', result_reference = ?,
                            target_id = coalesce(?, target_id), completed_at = ?
                        where id = ? and approval_state = 'APPROVED' and execution_state = 'APPROVED'
                          and completed_at is null
                        """)
                .params(resultReference, targetId, Timestamp.from(now), id)
                .update();
    }

    public void updatePayloadSummary(UUID id, String payloadSummary) {
        jdbc.sql("update cc_operation set payload_summary = cast(? as jsonb) where id = ?")
                .params(payloadSummary, id)
                .update();
    }
}
