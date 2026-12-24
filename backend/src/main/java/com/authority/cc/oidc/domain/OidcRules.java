package com.authority.cc.oidc.domain;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Règles OIDC/OAuth2 pures : PKCE S256, URI de redirection, scopes et types de clients. */
public final class OidcRules {

    public static final String SCOPE_OPENID = "openid";
    public static final String SCOPE_PROFILE = "profile";
    public static final String SCOPE_EMAIL = "email";
    public static final String SCOPE_OFFLINE = "offline_access";
    public static final List<String> SUPPORTED_SCOPES =
            List.of(SCOPE_OPENID, SCOPE_PROFILE, SCOPE_EMAIL, SCOPE_OFFLINE);
    public static final List<String> CLIENT_TYPES = List.of("PUBLIC", "CONFIDENTIAL");
    public static final String PKCE_S256 = "S256";

    private static final Pattern CLIENT_ID = Pattern.compile("^[a-z0-9][a-z0-9-]{2,63}$");
    private static final Pattern VERIFIER = Pattern.compile("^[A-Za-z0-9\\-._~]{43,128}$");
    private static final Pattern CHALLENGE = Pattern.compile("^[A-Za-z0-9_-]{43}$");

    private OidcRules() {}

    public static String normalizeClientType(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("clientType is required");
        }
        String value = raw.trim().toUpperCase(Locale.ROOT);
        if (!CLIENT_TYPES.contains(value)) {
            throw new IllegalArgumentException("clientType must be PUBLIC or CONFIDENTIAL");
        }
        return value;
    }

    public static boolean isValidClientId(String clientId) {
        return clientId != null && CLIENT_ID.matcher(clientId).matches();
    }

    public static List<String> validateRedirectUris(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            throw new IllegalArgumentException("At least one redirect URI is required");
        }
        if (raw.size() > 10) {
            throw new IllegalArgumentException("At most 10 redirect URIs are allowed");
        }
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String value : raw) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException("redirectUris must not contain blank entries");
            }
            String uri = value.trim();
            if (uri.length() > 500 || !isAllowedRedirectUri(uri)) {
                throw new IllegalArgumentException("Invalid redirect URI (https, or http on loopback, no wildcard): " + uri);
            }
            if (!seen.add(uri)) {
                throw new IllegalArgumentException("Duplicate redirect URI: " + uri);
            }
            out.add(uri);
        }
        return List.copyOf(out);
    }

    public static boolean isAllowedRedirectUri(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        if (value.contains("*") || value.chars().anyMatch(Character::isWhitespace)) {
            return false;
        }
        try {
            URI uri = new URI(value);
            if (!uri.isAbsolute() || uri.getHost() == null || uri.getFragment() != null || uri.getUserInfo() != null) {
                return false;
            }
            String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            if ("https".equals(scheme)) {
                return true;
            }
            if (!"http".equals(scheme)) {
                return false;
            }
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            return "localhost".equals(host) || "127.0.0.1".equals(host) || "[::1]".equals(host) || "::1".equals(host);
        } catch (URISyntaxException e) {
            return false;
        }
    }

    public static List<String> normalizeAllowedScopes(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of(SCOPE_OPENID, SCOPE_PROFILE, SCOPE_EMAIL);
        }
        return normalizeScopes(raw, SUPPORTED_SCOPES, true);
    }

    public static List<String> normalizeRequestedScopes(String raw, List<String> allowed) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("scope is required");
        }
        List<String> requested = new ArrayList<>();
        for (String token : raw.trim().split("\\s+")) {
            if (!token.isBlank()) {
                requested.add(token.trim());
            }
        }
        List<String> normalized = normalizeScopes(requested, allowed, false);
        if (!normalized.contains(SCOPE_OPENID)) {
            throw new IllegalArgumentException("scope must include openid");
        }
        return normalized;
    }

    private static List<String> normalizeScopes(List<String> raw, List<String> allowed, boolean allowEmpty) {
        Set<String> allowedSet = new HashSet<>(allowed);
        Set<String> requested = new HashSet<>();
        for (String value : raw) {
            if (value == null || value.isBlank()) {
                continue;
            }
            String scope = value.trim();
            if (!SUPPORTED_SCOPES.contains(scope)) {
                throw new IllegalArgumentException("Unsupported scope: " + scope);
            }
            if (!allowedSet.contains(scope)) {
                throw new IllegalArgumentException("Scope not allowed for this client: " + scope);
            }
            requested.add(scope);
        }
        List<String> out = new ArrayList<>();
        for (String scope : SUPPORTED_SCOPES) {
            if (requested.contains(scope)) {
                out.add(scope);
            }
        }
        if (out.isEmpty() && !allowEmpty) {
            throw new IllegalArgumentException("At least one scope is required");
        }
        return List.copyOf(out);
    }

    public static boolean isValidCodeChallenge(String challenge) {
        return challenge != null && CHALLENGE.matcher(challenge).matches();
    }

    public static String s256(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static boolean verifyPkceS256(String verifier, String challenge) {
        if (verifier == null || challenge == null || !VERIFIER.matcher(verifier).matches()) {
            return false;
        }
        String computed = s256(verifier);
        return MessageDigest.isEqual(
                computed.getBytes(StandardCharsets.US_ASCII), challenge.getBytes(StandardCharsets.US_ASCII));
    }

    public static boolean isValidNonce(String nonce) {
        return nonce == null || (nonce.length() <= 256 && nonce.chars().noneMatch(Character::isWhitespace));
    }
}
