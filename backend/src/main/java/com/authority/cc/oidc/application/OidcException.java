package com.authority.cc.oidc.application;

/** Erreur protocole OAuth2/OIDC (réponse JSON normalisée, Cache-Control no-store). */
public class OidcException extends RuntimeException {

    private final int status;
    private final String error;
    private final String description;
    private final boolean basicChallenge;
    private final boolean bearerChallenge;

    public OidcException(int status, String error, String description) {
        this(status, error, description, false, false);
    }

    public OidcException(
            int status, String error, String description, boolean basicChallenge, boolean bearerChallenge) {
        super(description);
        this.status = status;
        this.error = error;
        this.description = description;
        this.basicChallenge = basicChallenge;
        this.bearerChallenge = bearerChallenge;
    }

    public static OidcException invalidClient(String description) {
        return new OidcException(401, "invalid_client", description, true, false);
    }

    public static OidcException invalidGrant(String description) {
        return new OidcException(400, "invalid_grant", description);
    }

    public static OidcException invalidRequest(String description) {
        return new OidcException(400, "invalid_request", description);
    }

    public static OidcException invalidToken(String description) {
        return new OidcException(401, "invalid_token", description, false, true);
    }

    public int status() {
        return status;
    }

    public String error() {
        return error;
    }

    public String description() {
        return description;
    }

    public boolean basicChallenge() {
        return basicChallenge;
    }

    public boolean bearerChallenge() {
        return bearerChallenge;
    }
}
