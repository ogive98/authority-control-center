package com.authority.cc.instances.infrastructure.persistence;

import com.authority.cc.instances.domain.EnrollmentToken;
import com.authority.cc.instances.domain.Installation;
import com.authority.cc.instances.domain.ManagedInstance;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class InstanceStore {

    private static final RowMapper<ManagedInstance> INSTANCE_MAPPER = (rs, rowNum) -> new ManagedInstance(
            rs.getObject("id", UUID.class),
            rs.getObject("customer_id", UUID.class),
            rs.getObject("tenant_id", UUID.class),
            rs.getString("name"),
            rs.getString("edition_code"),
            rs.getString("environment"),
            rs.getString("status"),
            rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("updated_at").toInstant());

    private static final RowMapper<EnrollmentToken> TOKEN_MAPPER = (rs, rowNum) -> new EnrollmentToken(
            rs.getObject("id", UUID.class),
            rs.getObject("instance_id", UUID.class),
            rs.getString("status"),
            rs.getTimestamp("expires_at").toInstant(),
            rs.getTimestamp("created_at").toInstant(),
            instantOrNull(rs, "used_at"),
            instantOrNull(rs, "revoked_at"));

    private static final RowMapper<Installation> INSTALLATION_MAPPER = (rs, rowNum) -> new Installation(
            rs.getObject("id", UUID.class),
            rs.getObject("instance_id", UUID.class),
            rs.getString("machine_fingerprint"),
            rs.getString("public_key"),
            rs.getString("app_version"),
            rs.getString("platform"),
            rs.getString("hostname"),
            rs.getString("status"),
            rs.getTimestamp("enrolled_at").toInstant(),
            instantOrNull(rs, "last_seen_at"),
            rs.getString("last_health"),
            rs.getObject("last_clock_skew_ms") == null ? null : rs.getLong("last_clock_skew_ms"),
            instantOrNull(rs, "revoked_at"),
            rs.getString("revoked_reason"));

    private static final String INSTALLATION_COLUMNS =
            "id, instance_id, machine_fingerprint, public_key, app_version, platform, hostname, status,"
                    + " enrolled_at, last_seen_at, last_health, last_clock_skew_ms, revoked_at, revoked_reason";

    private final JdbcClient jdbc;

    public InstanceStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static Instant instantOrNull(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }

    public void insertInstance(ManagedInstance instance) {
        jdbc.sql("""
                insert into cc_managed_instance
                  (id, customer_id, tenant_id, name, edition_code, environment, status, created_at, updated_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)
                .params(
                        instance.id(),
                        instance.customerId(),
                        instance.tenantId(),
                        instance.name(),
                        instance.editionCode(),
                        instance.environment(),
                        instance.status(),
                        Timestamp.from(instance.createdAt()),
                        Timestamp.from(instance.updatedAt()))
                .update();
    }

    public Optional<ManagedInstance> findInstanceById(UUID id) {
        return jdbc.sql("""
                select id, customer_id, tenant_id, name, edition_code, environment, status, created_at, updated_at
                from cc_managed_instance where id = ?
                """)
                .param(id)
                .query(INSTANCE_MAPPER)
                .optional();
    }

    public List<ManagedInstance> listInstances(Instant before, int limit, String editionCode) {
        StringBuilder sql = new StringBuilder(
                "select id, customer_id, tenant_id, name, edition_code, environment, status, created_at, updated_at"
                        + " from cc_managed_instance where 1 = 1");
        List<Object> params = new java.util.ArrayList<>();
        if (editionCode != null) {
            sql.append(" and edition_code = ?");
            params.add(editionCode);
        }
        if (before != null) {
            sql.append(" and created_at < ?");
            params.add(Timestamp.from(before));
        }
        sql.append(" order by created_at desc, id desc limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString())
                .params(params)
                .query(INSTANCE_MAPPER)
                .list();
    }

    public List<ManagedInstance> listInstancesByCustomer(UUID customerId, int limit) {
        return jdbc.sql("""
                select id, customer_id, tenant_id, name, edition_code, environment, status, created_at, updated_at
                from cc_managed_instance where customer_id = ?
                order by created_at desc, id desc limit ?
                """)
                .params(customerId, limit)
                .query(INSTANCE_MAPPER)
                .list();
    }

    public int updateInstanceStatus(UUID id, String status, Instant updatedAt) {
        return jdbc.sql("update cc_managed_instance set status = ?, updated_at = ? where id = ?")
                .params(status, Timestamp.from(updatedAt), id)
                .update();
    }

    public int activatePendingInstance(UUID id, Instant updatedAt) {
        return jdbc.sql("""
                update cc_managed_instance set status = 'ACTIVE', updated_at = ?
                where id = ? and status = 'PENDING'
                """)
                .params(Timestamp.from(updatedAt), id)
                .update();
    }

    public void insertToken(UUID id, UUID instanceId, String tokenHash, Instant expiresAt, Instant createdAt) {
        jdbc.sql("""
                insert into cc_enrollment_token (id, instance_id, token_hash, status, expires_at, created_at)
                values (?, ?, ?, 'ACTIVE', ?, ?)
                """)
                .params(id, instanceId, tokenHash, Timestamp.from(expiresAt), Timestamp.from(createdAt))
                .update();
    }

    public Optional<EnrollmentToken> findTokenById(UUID id) {
        return jdbc.sql("""
                select id, instance_id, status, expires_at, created_at, used_at, revoked_at
                from cc_enrollment_token where id = ?
                """)
                .param(id)
                .query(TOKEN_MAPPER)
                .optional();
    }

    public Optional<EnrollmentToken> findTokenByHash(String tokenHash) {
        return jdbc.sql("""
                select id, instance_id, status, expires_at, created_at, used_at, revoked_at
                from cc_enrollment_token where token_hash = ?
                """)
                .param(tokenHash)
                .query(TOKEN_MAPPER)
                .optional();
    }

    public List<EnrollmentToken> listTokensByInstance(UUID instanceId) {
        return jdbc.sql("""
                select id, instance_id, status, expires_at, created_at, used_at, revoked_at
                from cc_enrollment_token where instance_id = ? order by created_at desc
                """)
                .param(instanceId)
                .query(TOKEN_MAPPER)
                .list();
    }

    public int consumeToken(UUID id, Instant now) {
        return jdbc.sql("""
                update cc_enrollment_token set status = 'USED', used_at = ?
                where id = ? and status = 'ACTIVE' and expires_at > ?
                """)
                .params(Timestamp.from(now), id, Timestamp.from(now))
                .update();
    }

    public int revokeToken(UUID id, Instant now) {
        return jdbc.sql("""
                update cc_enrollment_token set status = 'REVOKED', revoked_at = ?
                where id = ? and status = 'ACTIVE' and expires_at > ?
                """)
                .params(Timestamp.from(now), id, Timestamp.from(now))
                .update();
    }

    public void insertInstallation(Installation installation) {
        jdbc.sql("""
                insert into cc_installation
                  (id, instance_id, machine_fingerprint, public_key, app_version, platform, hostname,
                   status, enrolled_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)
                .params(
                        installation.id(),
                        installation.instanceId(),
                        installation.machineFingerprint(),
                        installation.publicKey(),
                        installation.appVersion(),
                        installation.platform(),
                        installation.hostname(),
                        installation.status(),
                        Timestamp.from(installation.enrolledAt()))
                .update();
    }

    public Optional<Installation> findInstallationById(UUID id) {
        return jdbc.sql("select " + INSTALLATION_COLUMNS + " from cc_installation where id = ?")
                .param(id)
                .query(INSTALLATION_MAPPER)
                .optional();
    }

    public List<Installation> listInstallationsByInstance(UUID instanceId) {
        return jdbc.sql("select " + INSTALLATION_COLUMNS
                        + " from cc_installation where instance_id = ? order by enrolled_at desc")
                .param(instanceId)
                .query(INSTALLATION_MAPPER)
                .list();
    }

    public int countActiveInstallations(UUID instanceId, UUID excludingId) {
        return jdbc.sql("""
                select count(*) from cc_installation
                where instance_id = ? and status = 'ACTIVE' and id <> ?
                """)
                .params(instanceId, excludingId)
                .query(Integer.class)
                .single();
    }

    public int recordHeartbeat(UUID id, String appVersion, String health, long clockSkewMs, Instant seenAt) {
        return jdbc.sql("""
                update cc_installation
                set app_version = ?, last_health = ?, last_clock_skew_ms = ?, last_seen_at = ?
                where id = ?
                """)
                .params(appVersion, health, clockSkewMs, Timestamp.from(seenAt), id)
                .update();
    }

    public int rotateInstallationKey(UUID id, String publicKey) {
        return jdbc.sql("""
                update cc_installation set public_key = ?
                where id = ? and status = 'ACTIVE'
                """)
                .params(publicKey, id)
                .update();
    }

    public int revokeInstallation(UUID id, Instant now, String reason) {
        return jdbc.sql("""
                update cc_installation set status = 'REVOKED', revoked_at = ?, revoked_reason = ?
                where id = ? and status = 'ACTIVE'
                """)
                .params(Timestamp.from(now), reason, id)
                .update();
    }
}
