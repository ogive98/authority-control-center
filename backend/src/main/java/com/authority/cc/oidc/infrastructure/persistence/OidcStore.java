package com.authority.cc.oidc.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Repository
public class OidcStore {

    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};

    private static final String CLIENT_COLUMNS = """
            id, client_id, client_secret_hash, name, client_type, edition_code, redirect_uris,
            post_logout_redirect_uris, scopes, status, created_at, created_by, updated_at, updated_by,
            disabled_at, disabled_reason
            """;

    private static final String CODE_COLUMNS = """
            code_hash, client_id, account_id, redirect_uri, scope, code_challenge, code_challenge_method,
            nonce, auth_time, created_at, expires_at, consumed_at, ip_address, user_agent
            """;

    private static final String REFRESH_COLUMNS = """
            id, family_id, token_hash, client_id, account_id, scope, auth_time, created_at, expires_at,
            rotated_at, revoked_at, replaced_by
            """;

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public OidcStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    // ---- Clients ----

    public void insertClient(OidcClientRow client) {
        jdbc.sql("""
                insert into cc_oidc_client
                  (id, client_id, client_secret_hash, name, client_type, edition_code, redirect_uris,
                   post_logout_redirect_uris, scopes, status, created_at, created_by, updated_at, updated_by)
                values (?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?)
                """)
                .params(
                        client.id(),
                        client.clientId(),
                        client.clientSecretHash(),
                        client.name(),
                        client.clientType(),
                        client.editionCode(),
                        json.writeValueAsString(client.redirectUris()),
                        json.writeValueAsString(client.postLogoutRedirectUris()),
                        json.writeValueAsString(client.scopes()),
                        client.status(),
                        ts(client.createdAt()),
                        client.createdBy(),
                        ts(client.updatedAt()),
                        client.updatedBy())
                .update();
    }

    public Optional<OidcClientRow> findClientById(UUID id) {
        return jdbc.sql("select " + CLIENT_COLUMNS + " from cc_oidc_client where id = ?")
                .param(id)
                .query((rs, rowNum) -> mapClient(rs))
                .optional();
    }

    public Optional<OidcClientRow> findClientByClientId(String clientId) {
        return jdbc.sql("select " + CLIENT_COLUMNS + " from cc_oidc_client where client_id = ?")
                .param(clientId)
                .query((rs, rowNum) -> mapClient(rs))
                .optional();
    }

    public List<OidcClientRow> listClients() {
        return jdbc.sql("select " + CLIENT_COLUMNS + " from cc_oidc_client order by created_at desc, id desc")
                .query((rs, rowNum) -> mapClient(rs))
                .list();
    }

    public int updateClientStatus(UUID id, String status, String reason, UUID updatedBy, Instant at) {
        return jdbc.sql("""
                update cc_oidc_client
                set status = ?::text,
                    disabled_at = case when ?::text = 'DISABLED' then ?::timestamptz else null end,
                    disabled_reason = case when ?::text = 'DISABLED' then ?::text else null end,
                    updated_at = ?, updated_by = ?
                where id = ?
                """)
                .params(status, status, ts(at), status, reason, ts(at), updatedBy, id)
                .update();
    }

    public int updateClientSecret(UUID id, String secretHash, UUID updatedBy, Instant at) {
        return jdbc.sql("""
                update cc_oidc_client set client_secret_hash = ?, updated_at = ?, updated_by = ? where id = ?
                """)
                .params(secretHash, ts(at), updatedBy, id)
                .update();
    }

    private OidcClientRow mapClient(ResultSet rs) throws SQLException {
        return new OidcClientRow(
                rs.getObject("id", UUID.class),
                rs.getString("client_id"),
                rs.getString("client_secret_hash"),
                rs.getString("name"),
                rs.getString("client_type"),
                rs.getString("edition_code"),
                readStringList(rs.getString("redirect_uris")),
                readStringList(rs.getString("post_logout_redirect_uris")),
                readStringList(rs.getString("scopes")),
                rs.getString("status"),
                instant(rs.getTimestamp("created_at")),
                rs.getObject("created_by", UUID.class),
                instant(rs.getTimestamp("updated_at")),
                rs.getObject("updated_by", UUID.class),
                instant(rs.getTimestamp("disabled_at")),
                rs.getString("disabled_reason"));
    }

    private List<String> readStringList(String raw) {
        try {
            List<String> values = json.readValue(raw == null ? "[]" : raw, STRING_LIST);
            return values == null ? List.of() : List.copyOf(values);
        } catch (Exception e) {
            throw new IllegalStateException("Stored OIDC JSON list is unreadable", e);
        }
    }

    // ---- Codes d'autorisation ----

    public void insertAuthCode(OidcAuthCodeRow code) {
        jdbc.sql("""
                insert into cc_oidc_auth_code
                  (code_hash, client_id, account_id, redirect_uri, scope, code_challenge, code_challenge_method,
                   nonce, auth_time, created_at, expires_at, ip_address, user_agent)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)
                .params(
                        code.codeHash(),
                        code.clientId(),
                        code.accountId(),
                        code.redirectUri(),
                        code.scope(),
                        code.codeChallenge(),
                        code.codeChallengeMethod(),
                        code.nonce(),
                        ts(code.authTime()),
                        ts(code.createdAt()),
                        ts(code.expiresAt()),
                        code.ipAddress(),
                        code.userAgent())
                .update();
    }

    public Optional<OidcAuthCodeRow> consumeAuthCode(String codeHash, Instant at) {
        return jdbc.sql("""
                update cc_oidc_auth_code set consumed_at = ?
                where code_hash = ? and consumed_at is null and expires_at > ?
                returning %s
                """.formatted(CODE_COLUMNS))
                .params(ts(at), codeHash, ts(at))
                .query((rs, rowNum) -> mapAuthCode(rs))
                .optional();
    }

    public Optional<OidcAuthCodeRow> findAuthCode(String codeHash) {
        return jdbc.sql("select " + CODE_COLUMNS + " from cc_oidc_auth_code where code_hash = ?")
                .param(codeHash)
                .query((rs, rowNum) -> mapAuthCode(rs))
                .optional();
    }

    private OidcAuthCodeRow mapAuthCode(ResultSet rs) throws SQLException {
        return new OidcAuthCodeRow(
                rs.getString("code_hash"),
                rs.getObject("client_id", UUID.class),
                rs.getObject("account_id", UUID.class),
                rs.getString("redirect_uri"),
                rs.getString("scope"),
                rs.getString("code_challenge"),
                rs.getString("code_challenge_method"),
                rs.getString("nonce"),
                instant(rs.getTimestamp("auth_time")),
                instant(rs.getTimestamp("created_at")),
                instant(rs.getTimestamp("expires_at")),
                instant(rs.getTimestamp("consumed_at")),
                rs.getString("ip_address"),
                rs.getString("user_agent"));
    }

    // ---- Jetons de rafraîchissement ----

    public void insertRefreshToken(OidcRefreshTokenRow token) {
        jdbc.sql("""
                insert into cc_oidc_refresh_token
                  (id, family_id, token_hash, client_id, account_id, scope, auth_time, created_at, expires_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)
                .params(
                        token.id(),
                        token.familyId(),
                        token.tokenHash(),
                        token.clientId(),
                        token.accountId(),
                        token.scope(),
                        ts(token.authTime()),
                        ts(token.createdAt()),
                        ts(token.expiresAt()))
                .update();
    }

    public Optional<OidcRefreshTokenRow> lockRefreshTokenByHash(String tokenHash) {
        return jdbc.sql("select " + REFRESH_COLUMNS + " from cc_oidc_refresh_token where token_hash = ? for update")
                .param(tokenHash)
                .query((rs, rowNum) -> mapRefresh(rs))
                .optional();
    }

    public int markRefreshRotated(UUID id, UUID replacedBy, Instant at) {
        return jdbc.sql("""
                update cc_oidc_refresh_token set rotated_at = ?, revoked_at = ?, replaced_by = ?
                where id = ? and rotated_at is null and revoked_at is null
                """)
                .params(ts(at), ts(at), replacedBy, id)
                .update();
    }

    public int revokeRefreshToken(UUID id, Instant at) {
        return jdbc.sql("""
                update cc_oidc_refresh_token set revoked_at = ? where id = ? and revoked_at is null
                """)
                .params(ts(at), id)
                .update();
    }

    public int revokeFamily(UUID familyId, Instant at) {
        return jdbc.sql("""
                update cc_oidc_refresh_token set revoked_at = ?
                where family_id = ? and revoked_at is null
                """)
                .params(ts(at), familyId)
                .update();
    }

    private OidcRefreshTokenRow mapRefresh(ResultSet rs) throws SQLException {
        return new OidcRefreshTokenRow(
                rs.getObject("id", UUID.class),
                rs.getObject("family_id", UUID.class),
                rs.getString("token_hash"),
                rs.getObject("client_id", UUID.class),
                rs.getObject("account_id", UUID.class),
                rs.getString("scope"),
                instant(rs.getTimestamp("auth_time")),
                instant(rs.getTimestamp("created_at")),
                instant(rs.getTimestamp("expires_at")),
                instant(rs.getTimestamp("rotated_at")),
                instant(rs.getTimestamp("revoked_at")),
                rs.getObject("replaced_by", UUID.class));
    }

    private static Timestamp ts(Instant value) {
        return value == null ? null : Timestamp.from(value);
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    public record OidcClientRow(
            UUID id,
            String clientId,
            String clientSecretHash,
            String name,
            String clientType,
            String editionCode,
            List<String> redirectUris,
            List<String> postLogoutRedirectUris,
            List<String> scopes,
            String status,
            Instant createdAt,
            UUID createdBy,
            Instant updatedAt,
            UUID updatedBy,
            Instant disabledAt,
            String disabledReason) {
        public boolean isActive() {
            return "ACTIVE".equals(status);
        }
    }

    public record OidcAuthCodeRow(
            String codeHash,
            UUID clientId,
            UUID accountId,
            String redirectUri,
            String scope,
            String codeChallenge,
            String codeChallengeMethod,
            String nonce,
            Instant authTime,
            Instant createdAt,
            Instant expiresAt,
            Instant consumedAt,
            String ipAddress,
            String userAgent) {}

    public record OidcRefreshTokenRow(
            UUID id,
            UUID familyId,
            String tokenHash,
            UUID clientId,
            UUID accountId,
            String scope,
            Instant authTime,
            Instant createdAt,
            Instant expiresAt,
            Instant rotatedAt,
            Instant revokedAt,
            UUID replacedBy) {}
}
