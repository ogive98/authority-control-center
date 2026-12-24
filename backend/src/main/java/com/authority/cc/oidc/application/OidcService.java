package com.authority.cc.oidc.application;

import com.authority.cc.customers.application.CustomerService;
import com.authority.cc.customers.domain.PlatformCustomer;
import com.authority.cc.oidc.application.OidcTokenService.SignedJwt;
import com.authority.cc.oidc.application.OidcTokenService.VerifiedJwt;
import com.authority.cc.oidc.domain.OidcRules;
import com.authority.cc.oidc.infrastructure.persistence.OidcStore;
import com.authority.cc.oidc.infrastructure.persistence.OidcStore.OidcAuthCodeRow;
import com.authority.cc.oidc.infrastructure.persistence.OidcStore.OidcClientRow;
import com.authority.cc.oidc.infrastructure.persistence.OidcStore.OidcRefreshTokenRow;
import com.authority.cc.portal.application.PortalAccountService.AuthenticatedPortalSession;
import com.authority.cc.portal.domain.PortalAccount;
import com.authority.cc.portal.infrastructure.persistence.PortalStore;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.crypto.Hashing;
import com.authority.cc.shared.error.ApiException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Fournisseur OIDC/OAuth2 (Authorization Code + PKCE S256, jetons EdDSA, refresh rotatif). */
@Service
public class OidcService {

    private final OidcStore store;
    private final OidcTokenService tokens;
    private final PortalStore portalStore;
    private final CustomerService customers;
    private final AuditService audit;
    private final String issuer;
    private final String portalPublicUrl;
    private final String audience;
    private final Duration authCodeTtl;
    private final Duration accessTokenTtl;
    private final Duration idTokenTtl;
    private final Duration refreshTokenTtl;

    public OidcService(
            OidcStore store,
            OidcTokenService tokens,
            PortalStore portalStore,
            CustomerService customers,
            AuditService audit,
            @Value("${cc.oidc.issuer:${cc.portal.public-url:http://localhost:4200}}") String issuer,
            @Value("${cc.portal.public-url:http://localhost:4200}") String portalPublicUrl,
            @Value("${cc.oidc.audience:authority-control-center}") String audience,
            @Value("${cc.oidc.auth-code-ttl:PT5M}") Duration authCodeTtl,
            @Value("${cc.oidc.access-token-ttl:PT15M}") Duration accessTokenTtl,
            @Value("${cc.oidc.id-token-ttl:PT1H}") Duration idTokenTtl,
            @Value("${cc.oidc.refresh-token-ttl:P30D}") Duration refreshTokenTtl) {
        this.store = store;
        this.tokens = tokens;
        this.portalStore = portalStore;
        this.customers = customers;
        this.audit = audit;
        this.issuer = stripTrailingSlash(issuer);
        this.portalPublicUrl = stripTrailingSlash(portalPublicUrl);
        this.audience = audience;
        this.authCodeTtl = authCodeTtl;
        this.accessTokenTtl = accessTokenTtl;
        this.idTokenTtl = idTokenTtl;
        this.refreshTokenTtl = refreshTokenTtl;
    }

    public Map<String, Object> discovery() {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("issuer", issuer);
        doc.put("authorization_endpoint", issuer + "/control/v1/oidc/authorize");
        doc.put("token_endpoint", issuer + "/control/v1/oidc/token");
        doc.put("userinfo_endpoint", issuer + "/control/v1/oidc/userinfo");
        doc.put("jwks_uri", issuer + "/control/v1/oidc/jwks");
        doc.put("revocation_endpoint", issuer + "/control/v1/oidc/revoke");
        doc.put("response_types_supported", List.of("code"));
        doc.put("grant_types_supported", List.of("authorization_code", "refresh_token"));
        doc.put("subject_types_supported", List.of("public"));
        doc.put("id_token_signing_alg_values_supported", List.of("EdDSA"));
        doc.put("scopes_supported", OidcRules.SUPPORTED_SCOPES);
        doc.put("token_endpoint_auth_methods_supported", List.of("client_secret_basic", "client_secret_post", "none"));
        doc.put("code_challenge_methods_supported", List.of(OidcRules.PKCE_S256));
        doc.put("claims_supported", List.of(
                "iss", "sub", "aud", "exp", "iat", "auth_time", "nonce", "email", "email_verified",
                "name", "preferred_username", "authority_edition"));
        return doc;
    }

    public Map<String, Object> jwks() {
        return Map.of("keys", tokens.jwks());
    }

    @Transactional
    public AuthorizeOutcome authorize(
            AuthenticatedPortalSession session,
            String clientId,
            String redirectUri,
            String responseType,
            String rawScope,
            String state,
            String nonce,
            String codeChallenge,
            String codeChallengeMethod,
            String authorizeUrl,
            String ipAddress,
            String userAgent) {
        OidcClientRow client = store.findClientByClientId(clientId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.BAD_REQUEST, "CC.OIDC_INVALID_REQUEST", "Unknown OIDC client"));
        if (!client.redirectUris().contains(redirectUri)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.OIDC_INVALID_REQUEST", "redirect_uri is not registered for this client");
        }
        if (!client.isActive()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.OIDC_CLIENT_DISABLED", "OIDC client is disabled");
        }
        if (state != null && state.length() > 500) {
            return errorRedirect(redirectUri, "invalid_request", "state is too long", null);
        }
        if (!"code".equals(responseType)) {
            return errorRedirect(redirectUri, "unsupported_response_type", "Only response_type=code is supported", state);
        }
        if (!OidcRules.PKCE_S256.equals(codeChallengeMethod) || !OidcRules.isValidCodeChallenge(codeChallenge)) {
            return errorRedirect(redirectUri, "invalid_request", "PKCE S256 code_challenge is required", state);
        }
        if (!OidcRules.isValidNonce(nonce)) {
            return errorRedirect(redirectUri, "invalid_request", "Invalid nonce", state);
        }
        List<String> scopes;
        try {
            scopes = OidcRules.normalizeRequestedScopes(rawScope, client.scopes());
        } catch (IllegalArgumentException e) {
            String error = e.getMessage() != null && e.getMessage().toLowerCase().contains("scope")
                    ? "invalid_scope"
                    : "invalid_request";
            return errorRedirect(redirectUri, error, e.getMessage(), state);
        }
        if (session == null) {
            String loginUrl = portalPublicUrl + "/connexion?redirect="
                    + URLEncoder.encode(authorizeUrl == null ? "" : authorizeUrl, StandardCharsets.UTF_8);
            return new AuthorizeOutcome(loginUrl, true);
        }
        Instant now = now();
        String rawCode = Hashing.randomToken(32);
        OidcAuthCodeRow code = new OidcAuthCodeRow(
                Hashing.sha256Hex(rawCode),
                client.id(),
                session.account().id(),
                redirectUri,
                String.join(" ", scopes),
                codeChallenge,
                OidcRules.PKCE_S256,
                nonce,
                now,
                now,
                now.plus(authCodeTtl),
                null,
                ipAddress,
                userAgent);
        store.insertAuthCode(code);
        audit.append(
                "CUSTOMER",
                session.account().id().toString(),
                "OIDC_AUTHORIZE_GRANTED",
                "OIDC_CLIENT",
                client.id().toString(),
                Map.of("clientId", client.clientId(), "scope", code.scope()));
        Map<String, String> params = new LinkedHashMap<>();
        params.put("code", rawCode);
        if (state != null && !state.isBlank()) {
            params.put("state", state);
        }
        return new AuthorizeOutcome(appendQuery(redirectUri, params), false);
    }

    @Transactional(noRollbackFor = OidcException.class)
    public TokenResult token(
            String grantType,
            String code,
            String redirectUri,
            String codeVerifier,
            String refreshToken,
            String clientIdParam,
            String clientSecretParam,
            String basicAuthorization) {
        ClientCredentials credentials = authenticateClient(clientIdParam, clientSecretParam, basicAuthorization);
        OidcClientRow client = credentials.client();
        if ("authorization_code".equals(grantType)) {
            return exchangeCode(client, code, redirectUri, codeVerifier);
        }
        if ("refresh_token".equals(grantType)) {
            return exchangeRefresh(client, refreshToken);
        }
        throw new OidcException(400, "unsupported_grant_type", "Supported grants: authorization_code, refresh_token");
    }

    private TokenResult exchangeCode(OidcClientRow client, String rawCode, String redirectUri, String codeVerifier) {
        if (rawCode == null || rawCode.isBlank()) {
            throw OidcException.invalidRequest("code is required");
        }
        String codeHash = Hashing.sha256Hex(rawCode);
        OidcAuthCodeRow existing = store.findAuthCode(codeHash)
                .orElseThrow(() -> OidcException.invalidGrant("Invalid authorization code"));
        if (!existing.clientId().equals(client.id()) || existing.consumedAt() != null
                || !existing.expiresAt().isAfter(now())) {
            throw OidcException.invalidGrant("Invalid or expired authorization code");
        }
        if (redirectUri == null || !redirectUri.equals(existing.redirectUri())) {
            throw OidcException.invalidGrant("redirect_uri does not match the authorization request");
        }
        if (!OidcRules.PKCE_S256.equals(existing.codeChallengeMethod())
                || !OidcRules.verifyPkceS256(codeVerifier, existing.codeChallenge())) {
            throw OidcException.invalidGrant("Invalid PKCE code_verifier");
        }
        Instant now = now();
        OidcAuthCodeRow consumed = store.consumeAuthCode(codeHash, now)
                .orElseThrow(() -> OidcException.invalidGrant("Authorization code was already used"));
        PortalAccount account = requireActiveAccount(consumed.accountId());
        List<String> scopes = Arrays.stream(consumed.scope().split("\\s+"))
                .filter(value -> !value.isBlank())
                .toList();
        IssuedRefresh newRefresh = null;
        if (scopes.contains(OidcRules.SCOPE_OFFLINE)) {
            newRefresh = issueRefresh(client, account, scopes, consumed.authTime(), UUID.randomUUID(), now);
        }
        audit.append(
                "CUSTOMER",
                account.id().toString(),
                "OIDC_TOKEN_ISSUED",
                "OIDC_CLIENT",
                client.id().toString(),
                Map.of(
                        "grant", "authorization_code",
                        "clientId", client.clientId(),
                        "scope", String.join(" ", scopes),
                        "refreshIssued", Boolean.toString(newRefresh != null)));
        return buildTokens(
                client, account, scopes, consumed.authTime(), consumed.nonce(),
                newRefresh == null ? null : newRefresh.raw(), now);
    }

    private TokenResult exchangeRefresh(OidcClientRow client, String rawRefresh) {
        if (rawRefresh == null || rawRefresh.isBlank()) {
            throw OidcException.invalidRequest("refresh_token is required");
        }
        Instant now = now();
        OidcRefreshTokenRow existing = store.lockRefreshTokenByHash(Hashing.sha256Hex(rawRefresh))
                .orElseThrow(() -> OidcException.invalidGrant("Invalid refresh token"));
        if (!existing.clientId().equals(client.id())) {
            throw OidcException.invalidGrant("Invalid refresh token");
        }
        if (existing.rotatedAt() != null) {
            store.revokeFamily(existing.familyId(), now);
            audit.appendAlways(
                    "CUSTOMER",
                    existing.accountId().toString(),
                    "OIDC_REFRESH_REUSE_DETECTED",
                    "OIDC_CLIENT",
                    client.id().toString(),
                    Map.of("familyId", existing.familyId().toString(), "clientId", client.clientId()));
            throw OidcException.invalidGrant("Refresh token reuse detected; token family revoked");
        }
        if (existing.revokedAt() != null || !existing.expiresAt().isAfter(now)) {
            throw OidcException.invalidGrant("Invalid or expired refresh token");
        }
        PortalAccount account = requireActiveAccount(existing.accountId());
        List<String> scopes = Arrays.stream(existing.scope().split("\\s+"))
                .filter(value -> !value.isBlank())
                .toList();
        IssuedRefresh newRefresh = issueRefresh(client, account, scopes, existing.authTime(), existing.familyId(), now);
        if (store.markRefreshRotated(existing.id(), newRefresh.id(), now) != 1) {
            throw OidcException.invalidGrant("Refresh token was already used");
        }
        audit.append(
                "CUSTOMER",
                account.id().toString(),
                "OIDC_TOKEN_ISSUED",
                "OIDC_CLIENT",
                client.id().toString(),
                Map.of(
                        "grant", "refresh_token",
                        "clientId", client.clientId(),
                        "scope", existing.scope(),
                        "refreshIssued", "true"));
        return buildTokens(client, account, scopes, existing.authTime(), null, newRefresh.raw(), now);
    }

    private IssuedRefresh issueRefresh(
            OidcClientRow client,
            PortalAccount account,
            List<String> scopes,
            Instant authTime,
            UUID familyId,
            Instant now) {
        String raw = Hashing.randomToken(32);
        UUID id = UUID.randomUUID();
        OidcRefreshTokenRow row = new OidcRefreshTokenRow(
                id,
                familyId,
                Hashing.sha256Hex(raw),
                client.id(),
                account.id(),
                String.join(" ", scopes),
                authTime,
                now,
                now.plus(refreshTokenTtl),
                null,
                null,
                null);
        store.insertRefreshToken(row);
        return new IssuedRefresh(id, raw);
    }

    private TokenResult buildTokens(
            OidcClientRow client,
            PortalAccount account,
            List<String> scopes,
            Instant authTime,
            String nonce,
            String refreshToken,
            Instant now) {
        long authSeconds = authTime.getEpochSecond();
        Map<String, Object> idClaims = new LinkedHashMap<>();
        idClaims.put("iss", issuer);
        idClaims.put("sub", account.id().toString());
        idClaims.put("aud", client.clientId());
        idClaims.put("azp", client.clientId());
        idClaims.put("iat", now.getEpochSecond());
        idClaims.put("exp", now.plus(idTokenTtl).getEpochSecond());
        idClaims.put("auth_time", authSeconds);
        if (nonce != null && !nonce.isBlank()) {
            idClaims.put("nonce", nonce);
        }
        addProfileClaims(idClaims, account, scopes, client);
        SignedJwt idToken = tokens.sign(idClaims);

        Map<String, Object> accessClaims = new LinkedHashMap<>();
        accessClaims.put("iss", issuer);
        accessClaims.put("sub", account.id().toString());
        accessClaims.put("aud", audience);
        accessClaims.put("client_id", client.clientId());
        accessClaims.put("scope", String.join(" ", scopes));
        accessClaims.put("iat", now.getEpochSecond());
        accessClaims.put("exp", now.plus(accessTokenTtl).getEpochSecond());
        accessClaims.put("jti", UUID.randomUUID().toString());
        accessClaims.put("auth_time", authSeconds);
        if (client.editionCode() != null) {
            accessClaims.put("authority_edition", client.editionCode());
        }
        SignedJwt accessToken = tokens.sign(accessClaims);
        return new TokenResult(
                accessToken.token(),
                "Bearer",
                accessTokenTtl.toSeconds(),
                idToken.token(),
                refreshToken,
                String.join(" ", scopes));
    }

    private void addProfileClaims(
            Map<String, Object> claims, PortalAccount account, List<String> scopes, OidcClientRow client) {
        if (scopes.contains(OidcRules.SCOPE_PROFILE)) {
            claims.put("name", account.displayName());
            claims.put("preferred_username", account.email());
        }
        if (scopes.contains(OidcRules.SCOPE_EMAIL)) {
            claims.put("email", account.email());
            claims.put("email_verified", true);
        }
        if (client.editionCode() != null) {
            claims.put("authority_edition", client.editionCode());
        }
    }

    public Map<String, Object> userinfo(String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
            throw OidcException.invalidToken("Bearer access token required");
        }
        String rawToken = authorizationHeader.substring(7).trim();
        VerifiedJwt verified = tokens.verify(rawToken)
                .orElseThrow(() -> OidcException.invalidToken("Invalid or expired access token"));
        Map<String, Object> claims = verified.claims();
        if (!issuer.equals(claims.get("iss")) || !audience.equals(claims.get("aud"))) {
            throw OidcException.invalidToken("Invalid token issuer or audience");
        }
        if (!(claims.get("sub") instanceof String subject)) {
            throw OidcException.invalidToken("Invalid token subject");
        }
        UUID accountId;
        try {
            accountId = UUID.fromString(subject);
        } catch (IllegalArgumentException e) {
            throw OidcException.invalidToken("Invalid token subject");
        }
        PortalAccount account = requireActiveAccount(accountId);
        String scope = claims.get("scope") instanceof String value ? value : "";
        List<String> scopes = Arrays.stream(scope.split("\\s+"))
                .filter(item -> !item.isBlank())
                .toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sub", account.id().toString());
        if (scopes.contains(OidcRules.SCOPE_PROFILE)) {
            result.put("name", account.displayName());
            result.put("preferred_username", account.email());
        }
        if (scopes.contains(OidcRules.SCOPE_EMAIL)) {
            result.put("email", account.email());
            result.put("email_verified", true);
        }
        if (claims.get("authority_edition") instanceof String edition) {
            result.put("authority_edition", edition);
        }
        return result;
    }

    @Transactional
    public void revoke(String rawToken, String clientIdParam, String clientSecretParam, String basicAuthorization) {
        ClientCredentials credentials = authenticateClient(clientIdParam, clientSecretParam, basicAuthorization);
        if (rawToken == null || rawToken.isBlank()) {
            return;
        }
        Instant now = now();
        store.lockRefreshTokenByHash(Hashing.sha256Hex(rawToken))
                .filter(row -> row.clientId().equals(credentials.client().id()))
                .ifPresent(row -> {
                    int revoked = store.revokeFamily(row.familyId(), now);
                    audit.append(
                            "CUSTOMER",
                            row.accountId().toString(),
                            "OIDC_TOKEN_REVOKED",
                            "OIDC_CLIENT",
                            credentials.client().id().toString(),
                            Map.of(
                                    "clientId", credentials.client().clientId(),
                                    "familyId", row.familyId().toString(),
                                    "revoked", Integer.toString(revoked)));
                });
    }

    private ClientCredentials authenticateClient(
            String clientIdParam, String clientSecretParam, String basicAuthorization) {
        String clientId = clientIdParam;
        String clientSecret = clientSecretParam;
        if (basicAuthorization != null && !basicAuthorization.isBlank()) {
            if (!basicAuthorization.regionMatches(true, 0, "Basic ", 0, 6)) {
                throw OidcException.invalidClient("Malformed Authorization header");
            }
            String decoded;
            try {
                decoded = new String(
                        Base64.getDecoder().decode(basicAuthorization.substring(6).trim()), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                throw OidcException.invalidClient("Malformed client credentials");
            }
            int colon = decoded.indexOf(':');
            if (colon <= 0) {
                throw OidcException.invalidClient("Malformed client credentials");
            }
            String basicId = decoded.substring(0, colon);
            String basicSecret = decoded.substring(colon + 1);
            if (clientId != null && !clientId.isBlank() && !clientId.equals(basicId)) {
                throw OidcException.invalidClient("Conflicting client_id");
            }
            clientId = basicId;
            clientSecret = basicSecret;
        }
        if (clientId == null || clientId.isBlank()) {
            throw OidcException.invalidClient("client_id is required");
        }
        OidcClientRow client = store.findClientByClientId(clientId.trim())
                .orElseThrow(() -> OidcException.invalidClient("Unknown client"));
        if (!client.isActive()) {
            throw OidcException.invalidClient("Client is disabled");
        }
        if ("PUBLIC".equals(client.clientType())) {
            if (clientSecret != null && !clientSecret.isBlank()) {
                throw OidcException.invalidClient("Public clients must not send a client secret");
            }
            return new ClientCredentials(client);
        }
        if (clientSecret == null || clientSecret.isBlank() || client.clientSecretHash() == null
                || !Hashing.constantTimeEquals(
                        Hashing.sha256Hex(clientSecret), client.clientSecretHash())) {
            throw OidcException.invalidClient("Invalid client credentials");
        }
        return new ClientCredentials(client);
    }

    private PortalAccount requireActiveAccount(UUID accountId) {
        PortalAccount account = portalStore.findAccountById(accountId)
                .filter(PortalAccount::isActive)
                .orElseThrow(() -> OidcException.invalidGrant("Account is unavailable"));
        PlatformCustomer customer = customers.require(account.customerId());
        if (!"ACTIVE".equals(customer.status())) {
            throw OidcException.invalidGrant("Account is unavailable");
        }
        return account;
    }

    private static AuthorizeOutcome errorRedirect(
            String redirectUri, String error, String description, String state) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("error", error);
        if (description != null && !description.isBlank()) {
            params.put("error_description", description);
        }
        if (state != null && !state.isBlank()) {
            params.put("state", state);
        }
        return new AuthorizeOutcome(appendQuery(redirectUri, params), false);
    }

    private static String appendQuery(String uri, Map<String, String> params) {
        StringBuilder sb = new StringBuilder(uri);
        boolean first = !uri.contains("?");
        for (Map.Entry<String, String> entry : params.entrySet()) {
            sb.append(first ? '?' : '&');
            first = false;
            sb.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
        }
        return sb.toString();
    }

    private static String stripTrailingSlash(String value) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    private record ClientCredentials(OidcClientRow client) {}

    private record IssuedRefresh(UUID id, String raw) {}

    public record AuthorizeOutcome(String redirectUrl, boolean loginRequired) {}

    public record TokenResult(
            String accessToken,
            String tokenType,
            long expiresIn,
            String idToken,
            String refreshToken,
            String scope) {
        public Map<String, Object> toResponseMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("access_token", accessToken);
            map.put("token_type", tokenType);
            map.put("expires_in", expiresIn);
            map.put("id_token", idToken);
            if (refreshToken != null) {
                map.put("refresh_token", refreshToken);
            }
            map.put("scope", scope);
            return map;
        }
    }
}
