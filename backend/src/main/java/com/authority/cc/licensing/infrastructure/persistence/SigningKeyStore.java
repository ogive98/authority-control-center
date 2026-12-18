package com.authority.cc.licensing.infrastructure.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class SigningKeyStore {

    public record SigningKeyRecord(
            String keyId, String algorithm, String publicKey, String privateKey, String status, Instant createdAt) {}

    private static final RowMapper<SigningKeyRecord> MAPPER = (rs, rowNum) -> new SigningKeyRecord(
            rs.getString("key_id"),
            rs.getString("algorithm"),
            rs.getString("public_key"),
            rs.getString("private_key_pkcs8"),
            rs.getString("status"),
            rs.getTimestamp("created_at").toInstant());

    private final JdbcClient jdbc;

    public SigningKeyStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<SigningKeyRecord> findActive() {
        return jdbc.sql("""
                select key_id, algorithm, public_key, private_key_pkcs8, status, created_at
                from cc_signing_key where status = 'ACTIVE' order by created_at desc limit 1
                """)
                .query(MAPPER)
                .optional();
    }

    public void insert(String keyId, String algorithm, String publicKey, String privateKey, Instant createdAt) {
        jdbc.sql("""
                insert into cc_signing_key (key_id, algorithm, public_key, private_key_pkcs8, status, created_at)
                values (?, ?, ?, ?, 'ACTIVE', ?)
                """)
                .params(keyId, algorithm, publicKey, privateKey, Timestamp.from(createdAt))
                .update();
    }
}
