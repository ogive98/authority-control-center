package com.authority.cc.identity.infrastructure.persistence;

import com.authority.cc.identity.domain.Operator;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class OperatorStore {

    private static final String OPERATOR_COLUMNS =
            "id, email, display_name, password_hash, totp_secret_enc, roles, status, created_at";

    private static final RowMapper<Operator> OPERATOR_MAPPER = (rs, rowNum) -> new Operator(
            rs.getObject("id", UUID.class),
            rs.getString("email"),
            rs.getString("display_name"),
            rs.getString("password_hash"),
            rs.getString("totp_secret_enc"),
            readRoles(rs),
            rs.getString("status"),
            rs.getTimestamp("created_at").toInstant());

    private static final RowMapper<SessionRecord> SESSION_MAPPER = (rs, rowNum) -> {
        Operator operator = new Operator(
                rs.getObject("operator_id", UUID.class),
                rs.getString("email"),
                rs.getString("display_name"),
                rs.getString("password_hash"),
                rs.getString("totp_secret_enc"),
                readRoles(rs),
                rs.getString("status"),
                rs.getTimestamp("created_at").toInstant());
        Timestamp revoked = rs.getTimestamp("revoked_at");
        return new SessionRecord(
                rs.getObject("session_id", UUID.class),
                rs.getString("csrf_hash"),
                rs.getTimestamp("expires_at").toInstant(),
                revoked == null ? null : revoked.toInstant(),
                operator);
    };

    private final JdbcClient jdbc;

    public OperatorStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public boolean emailExists(String email) {
        return jdbc.sql("select count(*) from cc_operator where email = ?")
                        .param(email)
                        .query(Long.class)
                        .single()
                > 0;
    }

    public Optional<Operator> findByEmail(String email) {
        return jdbc.sql("select " + OPERATOR_COLUMNS + " from cc_operator where email = ?")
                .param(email)
                .query(OPERATOR_MAPPER)
                .optional();
    }

    public Optional<Operator> findById(UUID id) {
        return jdbc.sql("select " + OPERATOR_COLUMNS + " from cc_operator where id = ?")
                .param(id)
                .query(OPERATOR_MAPPER)
                .optional();
    }

    public void insert(Operator operator) {
        jdbc.sql("""
                insert into cc_operator
                  (id, email, display_name, password_hash, totp_secret_enc, roles, status, created_at, updated_at)
                values (?, ?, ?, ?, ?, string_to_array(?, ','), ?, ?, ?)
                """)
                .params(
                        operator.id(),
                        operator.email(),
                        operator.displayName(),
                        operator.passwordHash(),
                        operator.totpSecretEnc(),
                        String.join(",", operator.roles()),
                        operator.status(),
                        Timestamp.from(operator.createdAt()),
                        Timestamp.from(operator.createdAt()))
                .update();
    }

    public void insertSession(
            UUID id,
            UUID operatorId,
            String tokenHash,
            String csrfHash,
            Instant createdAt,
            Instant expiresAt,
            String ipAddress,
            String userAgent) {
        jdbc.sql("""
                insert into cc_operator_session
                  (id, operator_id, token_hash, csrf_hash, created_at, expires_at, ip_address, user_agent)
                values (?, ?, ?, ?, ?, ?, ?, ?)
                """)
                .params(
                        id,
                        operatorId,
                        tokenHash,
                        csrfHash,
                        Timestamp.from(createdAt),
                        Timestamp.from(expiresAt),
                        ipAddress,
                        userAgent)
                .update();
    }

    public Optional<SessionRecord> findSessionByTokenHash(String tokenHash) {
        return jdbc.sql("""
                select s.id as session_id, s.csrf_hash as csrf_hash, s.expires_at as expires_at,
                       s.revoked_at as revoked_at,
                       o.id as operator_id, o.email as email, o.display_name as display_name,
                       o.password_hash as password_hash, o.totp_secret_enc as totp_secret_enc,
                       o.roles as roles, o.status as status, o.created_at as created_at
                from cc_operator_session s
                join cc_operator o on o.id = s.operator_id
                where s.token_hash = ?
                """)
                .param(tokenHash)
                .query(SESSION_MAPPER)
                .optional();
    }

    public void revokeSession(UUID sessionId, Instant revokedAt) {
        jdbc.sql("update cc_operator_session set revoked_at = ? where id = ? and revoked_at is null")
                .params(Timestamp.from(revokedAt), sessionId)
                .update();
    }

    public List<RecoveryCodeRecord> findUnusedRecoveryCodes(UUID operatorId) {
        return jdbc.sql("""
                select id, batch_id, code_hash
                from cc_operator_recovery_code
                where operator_id = ? and used_at is null
                order by position
                """)
                .param(operatorId)
                .query((rs, rowNum) -> new RecoveryCodeRecord(
                        rs.getObject("id", UUID.class),
                        rs.getObject("batch_id", UUID.class),
                        rs.getString("code_hash")))
                .list();
    }

    public void insertRecoveryCode(
            UUID id, UUID operatorId, UUID batchId, int position, String codeHash, Instant createdAt) {
        jdbc.sql("""
                insert into cc_operator_recovery_code
                  (id, operator_id, batch_id, position, code_hash, created_at)
                values (?, ?, ?, ?, ?, ?)
                """)
                .params(id, operatorId, batchId, position, codeHash, Timestamp.from(createdAt))
                .update();
    }

    public void consumeRecoveryBatch(UUID operatorId, UUID batchId, Instant usedAt) {
        jdbc.sql("""
                update cc_operator_recovery_code
                set used_at = ?
                where operator_id = ? and batch_id = ? and used_at is null
                """)
                .params(Timestamp.from(usedAt), operatorId, batchId)
                .update();
    }

    public long countRecentFailures(String kind, String email, Instant since) {
        return jdbc.sql("""
                select count(*)
                from cc_operator_login_attempt
                where kind = ? and success = false and email = ? and attempted_at >= ?
                """)
                .params(kind, email, Timestamp.from(since))
                .query(Long.class)
                .single();
    }

    public void recordAttempt(
            UUID operatorId, String email, String kind, boolean success, String ipAddress, Instant attemptedAt) {
        jdbc.sql("""
                insert into cc_operator_login_attempt
                  (operator_id, email, kind, success, ip_address, attempted_at)
                values (cast(? as uuid), ?, ?, ?, ?, ?)
                """)
                .params(
                        operatorId == null ? null : operatorId.toString(),
                        email,
                        kind,
                        success,
                        ipAddress,
                        Timestamp.from(attemptedAt))
                .update();
    }

    private static List<String> readRoles(ResultSet rs) throws SQLException {
        Array array = rs.getArray("roles");
        if (array == null) {
            return List.of();
        }
        Object raw = array.getArray();
        if (raw instanceof String[] values) {
            return List.of(values);
        }
        if (raw instanceof Object[] values) {
            return Arrays.stream(values).map(String::valueOf).toList();
        }
        return List.of();
    }

    public record SessionRecord(
            UUID sessionId, String csrfHash, Instant expiresAt, Instant revokedAt, Operator operator) {}

    public record RecoveryCodeRecord(UUID id, UUID batchId, String codeHash) {}
}
