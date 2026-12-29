package com.authority.cc.agent.infrastructure.persistence;

import com.authority.cc.agent.domain.AgentCertificate;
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
public class AgentCertificateStore {

    private static final RowMapper<AgentCertificate> MAPPER = (rs, rowNum) -> new AgentCertificate(
            rs.getObject("id", UUID.class),
            rs.getObject("installation_id", UUID.class),
            rs.getString("serial_number"),
            rs.getString("subject_dn"),
            rs.getString("certificate_pem"),
            rs.getString("fingerprint_sha256"),
            rs.getString("status"),
            rs.getTimestamp("issued_at").toInstant(),
            rs.getTimestamp("expires_at").toInstant(),
            instantOrNull(rs, "revoked_at"),
            rs.getString("revocation_reason"));

    private static final String COLUMNS =
            "id, installation_id, serial_number, subject_dn, certificate_pem, fingerprint_sha256, status,"
                    + " issued_at, expires_at, revoked_at, revocation_reason";

    private final JdbcClient jdbc;

    public AgentCertificateStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static Instant instantOrNull(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }

    public void insert(
            UUID id,
            UUID installationId,
            String serialNumber,
            String subjectDn,
            String publicKeySpki,
            String certificatePem,
            String fingerprintSha256,
            Instant issuedAt,
            Instant expiresAt) {
        jdbc.sql("""
                insert into cc_agent_certificate
                  (id, installation_id, serial_number, subject_dn, public_key_spki, certificate_pem,
                   fingerprint_sha256, status, issued_at, expires_at)
                values (?, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?, ?)
                """)
                .params(
                        id,
                        installationId,
                        serialNumber,
                        subjectDn,
                        publicKeySpki,
                        certificatePem,
                        fingerprintSha256,
                        Timestamp.from(issuedAt),
                        Timestamp.from(expiresAt))
                .update();
    }

    public Optional<AgentCertificate> findById(UUID id) {
        return jdbc.sql("select " + COLUMNS + " from cc_agent_certificate where id = ?")
                .param(id)
                .query(MAPPER)
                .optional();
    }

    public Optional<AgentCertificate> findByFingerprint(String fingerprintSha256) {
        return jdbc.sql("select " + COLUMNS + " from cc_agent_certificate where fingerprint_sha256 = ?")
                .param(fingerprintSha256)
                .query(MAPPER)
                .optional();
    }

    public Optional<AgentCertificate> findActiveByInstallation(UUID installationId) {
        return jdbc.sql("select " + COLUMNS
                        + " from cc_agent_certificate where installation_id = ? and status = 'ACTIVE'")
                .param(installationId)
                .query(MAPPER)
                .optional();
    }

    public List<AgentCertificate> listByInstallation(UUID installationId) {
        return jdbc.sql("select " + COLUMNS
                        + " from cc_agent_certificate where installation_id = ? order by issued_at desc")
                .param(installationId)
                .query(MAPPER)
                .list();
    }

    public int revokeActive(UUID installationId, Instant now, String reason) {
        return jdbc.sql("""
                update cc_agent_certificate
                set status = 'REVOKED', revoked_at = ?, revocation_reason = ?
                where installation_id = ? and status = 'ACTIVE'
                """)
                .params(Timestamp.from(now), reason, installationId)
                .update();
    }

    public int revoke(UUID id, Instant now, String reason) {
        return jdbc.sql("""
                update cc_agent_certificate
                set status = 'REVOKED', revoked_at = ?, revocation_reason = ?
                where id = ? and status = 'ACTIVE'
                """)
                .params(Timestamp.from(now), reason, id)
                .update();
    }
}
