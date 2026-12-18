package com.authority.cc.operations.infrastructure.persistence;

import com.authority.cc.operations.domain.Operation;
import java.sql.Timestamp;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class OperationStore {

    private static final String COLUMNS =
            "id, operation_type, target_type, target_id, requested_by, requested_at, reason, risk_level,"
                    + " approval_state, execution_state, idempotency_key, result_reference, correlation_id, completed_at";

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
            rs.getTimestamp("completed_at") == null ? null : rs.getTimestamp("completed_at").toInstant());

    private final JdbcClient jdbc;

    public OperationStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(Operation op) {
        jdbc.sql("""
                insert into cc_operation
                  (id, operation_type, target_type, target_id, requested_by, requested_at, reason, risk_level,
                   approval_state, execution_state, idempotency_key, result_reference, correlation_id, completed_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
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
                        op.completedAt() == null ? null : Timestamp.from(op.completedAt()))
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
}
