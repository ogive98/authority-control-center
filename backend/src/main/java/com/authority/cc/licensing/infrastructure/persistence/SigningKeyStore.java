package com.authority.cc.licensing.infrastructure.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class SigningKeyStore {

    public record SigningKeyRecord(
            String keyId,
            String algorithm,
            String publicKey,
            String privateKey,
            String privateKeyEnc,
            String status,
            Instant createdAt) {}

    private static final RowMapper<SigningKeyRecord> MAPPER = (rs, rowNum) -> new SigningKeyRecord(
            rs.getString("key_id"),
            rs.getString("algorithm"),
            rs.getString("public_key"),
            rs.getString("private_key_pkcs8"),
            rs.getString("private_key_pkcs8_enc"),
            rs.getString("status"),
            rs.getTimestamp("created_at").toInstant());

    private static final String COLUMNS =
            "key_id, algorithm, public_key, private_key_pkcs8, private_key_pkcs8_enc, status, created_at";

    private final JdbcClient jdbc;

    public SigningKeyStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<SigningKeyRecord> findActive() {
        return jdbc.sql("select " + COLUMNS + " from cc_signing_key where status = 'ACTIVE' order by created_at desc limit 1")
                .query(MAPPER)
                .optional();
    }

    public List<SigningKeyRecord> findAll() {
        return jdbc.sql("select " + COLUMNS + " from cc_signing_key order by created_at")
                .query(MAPPER)
                .list();
    }

    public void insertEncrypted(
            String keyId, String algorithm, String publicKey, String privateKeyEnc, Instant createdAt) {
        jdbc.sql("""
                insert into cc_signing_key (key_id, algorithm, public_key, private_key_pkcs8_enc, status, created_at)
                values (?, ?, ?, ?, 'ACTIVE', ?)
                """)
                .params(keyId, algorithm, publicKey, privateKeyEnc, Timestamp.from(createdAt))
                .update();
    }

    public int encryptPlaintext(String keyId, String privateKeyEnc) {
        return jdbc.sql("""
                        update cc_signing_key set private_key_pkcs8_enc = ?, private_key_pkcs8 = null where key_id = ?
                        """)
                .params(privateKeyEnc, keyId)
                .update();
    }

    public int reEncrypt(String keyId, String privateKeyEnc) {
        return jdbc.sql("update cc_signing_key set private_key_pkcs8_enc = ? where key_id = ?")
                .params(privateKeyEnc, keyId)
                .update();
    }
}
