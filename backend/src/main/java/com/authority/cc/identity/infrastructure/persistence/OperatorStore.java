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
            "id, email, display_name, password_hash, totp_secret_enc, roles, status, created_at, "
                    + "disabled_at, disabled_reason, must_change_password, password_changed_at";

    private static final RowMapper<Operator> OPERATOR_MAPPER = (rs, rowNum) -> new Operator(
            rs.getObject("id", UUID.class),
            rs.getString("email"),
            rs.getString("display_name"),
            rs.getString("password_hash"),
            rs.getString("totp_secret_enc"),
            readRoles(rs),
            rs.getString("status"),
            rs.getTimestamp("created_at").toInstant(),
            nullableInstant(rs, "disabled_at"),
            rs.getString("disabled_reason"),
            rs.getBoolean("must_change_password"),
            nullableInstant(rs, "password_changed_at"));

    private static final RowMapper<SessionRecord> SESSION_MAPPER = (rs, rowNum) -> {
        Operator operator = new Operator(
                rs.getObject("operator_id", UUID.class),
                rs.getString("email"),
                rs.getString("display_name"),
                rs.getString("password_hash"),
                rs.getString("totp_secret_enc"),
                readRoles(rs),
                rs.getString("status"),
                rs.getTimestamp("created_at").toInstant(),
                nullableInstant(rs, "disabled_at"),
                rs.getString("disabled_reason"),
                rs.getBoolean("must_change_password"),
                nullableInstant(rs, "password_changed_at"));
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

    public List<Operator> findAll() {
        return jdbc.sql("select " + OPERATOR_COLUMNS + " from cc_operator order by created_at, id")
                .query(OPERATOR_MAPPER)
                .list();
    }

    public List<OperatorSummary> listSummaries(Instant now) {
        return jdbc.sql("""
                select o.id, o.email, o.display_name, o.roles, o.status, o.created_at,
                       o.disabled_at, o.disabled_reason, o.must_change_password, o.password_changed_at,
                       (select count(*) from cc_operator_session s
                         where s.operator_id = o.id and s.revoked_at is null and s.expires_at > ?) as active_sessions
                from cc_operator o
                order by o.created_at desc, o.id desc
                """)
                .param(Timestamp.from(now))
                .query((rs, rowNum) -> new OperatorSummary(
                        rs.getObject("id", UUID.class),
                        rs.getString("email"),
                        rs.getString("display_name"),
                        readRoles(rs),
                        rs.getString("status"),
                        rs.getTimestamp("created_at").toInstant(),
                        nullableInstant(rs, "disabled_at"),
                        rs.getString("disabled_reason"),
                        rs.getBoolean("must_change_password"),
                        nullableInstant(rs, "password_changed_at"),
                        rs.getLong("active_sessions")))
                .list();
    }

    public void insert(Operator operator) {
        jdbc.sql("""
                insert into cc_operator
                  (id, email, display_name, password_hash, totp_secret_enc, roles, status,
                   must_change_password, created_at, updated_at)
                values (?, ?, ?, ?, ?, string_to_array(?, ','), ?, ?, ?, ?)
                """)
                .params(
                        operator.id(),
                        operator.email(),
                        operator.displayName(),
                        operator.passwordHash(),
                        operator.totpSecretEnc(),
                        String.join(",", operator.roles()),
                        operator.status(),
                        operator.mustChangePassword(),
                        Timestamp.from(operator.createdAt()),
                        Timestamp.from(operator.createdAt()))
                .update();
    }

    public int updatePassword(UUID id, String passwordHash, boolean mustChangePassword, Instant now) {
        return jdbc.sql("""
                        update cc_operator
                        set password_hash = ?, must_change_password = ?, password_changed_at = ?, updated_at = ?
                        where id = ?
                        """)
                .params(passwordHash, mustChangePassword, Timestamp.from(now), Timestamp.from(now), id)
                .update();
    }

    public int updateTotpSecret(UUID id, String totpSecretEnc, Instant now) {
        return jdbc.sql("update cc_operator set totp_secret_enc = ?, updated_at = ? where id = ?")
                .params(totpSecretEnc, Timestamp.from(now), id)
                .update();
    }

    public int disable(UUID id, String reason, Instant now) {
        return jdbc.sql("""
                        update cc_operator
                        set status = 'DISABLED', disabled_at = ?, disabled_reason = ?, updated_at = ?
                        where id = ? and status = 'ACTIVE'
                        """)
                .params(Timestamp.from(now), reason, Timestamp.from(now), id)
                .update();
    }

    public int enable(UUID id, Instant now) {
        return jdbc.sql("""
                        update cc_operator
                        set status = 'ACTIVE', disabled_at = null, disabled_reason = null, updated_at = ?
                        where id = ? and status = 'DISABLED'
                        """)
                .params(Timestamp.from(now), id)
                .update();
    }

    public long countActiveAdmins() {
        return jdbc.sql("select count(*) from cc_operator where status = 'ACTIVE' and 'ADMIN' = any(roles)")
                .query(Long.class)
                .single();
    }

    public int updateRoles(UUID id, List<String> roles, Instant now) {
        return jdbc.sql("""
                        update cc_operator
                        set roles = string_to_array(?, ','), updated_at = ?
                        where id = ?
                        """)
                .params(String.join(",", roles), Timestamp.from(now), id)
                .update();
    }

    public List<ActiveSessionRow> listActiveSessions(UUID operatorId, Instant now) {
        return jdbc.sql("""
                select id, created_at, expires_at, ip_address, user_agent
                from cc_operator_session
                where operator_id = ? and revoked_at is null and expires_at > ?
                order by created_at asc, id asc
                """)
                .params(operatorId, Timestamp.from(now))
                .query((rs, rowNum) -> new ActiveSessionRow(
                        rs.getObject("id", UUID.class),
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("expires_at").toInstant(),
                        rs.getString("ip_address"),
                        rs.getString("user_agent")))
                .list();
    }

    public int revokeSessionOfOperator(UUID operatorId, UUID sessionId, Instant now) {
        return jdbc.sql("""
                        update cc_operator_session
                        set revoked_at = ?
                        where id = ? and operator_id = ? and revoked_at is null and expires_at > ?
                        """)
                .params(Timestamp.from(now), sessionId, operatorId, Timestamp.from(now))
                .update();
    }

    public int consumeAllUnusedRecoveryCodes(UUID operatorId, Instant now) {
        return jdbc.sql("""
                        update cc_operator_recovery_code
                        set used_at = ?
                        where operator_id = ? and used_at is null
                        """)
                .params(Timestamp.from(now), operatorId)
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
                       o.roles as roles, o.status as status, o.created_at as created_at,
                       o.disabled_at as disabled_at, o.disabled_reason as disabled_reason,
                       o.must_change_password as must_change_password,
                       o.password_changed_at as password_changed_at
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

    public int revokeAllSessions(UUID operatorId, Instant now) {
        return jdbc.sql("""
                        update cc_operator_session
                        set revoked_at = ?
                        where operator_id = ? and revoked_at is null and expires_at > ?
                        """)
                .params(Timestamp.from(now), operatorId, Timestamp.from(now))
                .update();
    }

    public int revokeOtherSessions(UUID operatorId, UUID keepSessionId, Instant now) {
        return jdbc.sql("""
                        update cc_operator_session
                        set revoked_at = ?
                        where operator_id = ? and id <> ? and revoked_at is null and expires_at > ?
                        """)
                .params(Timestamp.from(now), operatorId, keepSessionId, Timestamp.from(now))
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

    private static Instant nullableInstant(ResultSet rs, String column) throws SQLException {
        Timestamp timestamp = rs.getTimestamp(column);
        return timestamp == null ? null : timestamp.toInstant();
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

    public record OperatorSummary(
            UUID id,
            String email,
            String displayName,
            List<String> roles,
            String status,
            Instant createdAt,
            Instant disabledAt,
            String disabledReason,
            boolean mustChangePassword,
            Instant passwordChangedAt,
            long activeSessions) {}

    public record SessionRecord(
            UUID sessionId, String csrfHash, Instant expiresAt, Instant revokedAt, Operator operator) {}

    public record ActiveSessionRow(
            UUID sessionId, Instant createdAt, Instant expiresAt, String ipAddress, String userAgent) {}

    public record RecoveryCodeRecord(UUID id, UUID batchId, String codeHash) {}
}
