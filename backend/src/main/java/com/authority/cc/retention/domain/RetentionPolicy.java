package com.authority.cc.retention.domain;

import java.time.Instant;
import java.time.Duration;
import java.util.Map;

/**
 * Politique de rétention d'exploitation (L20, CC-ADR-030) — domaine pur. Chaque cible ne purge que
 * des données périssables déjà mortes (tentatives anciennes, sessions closes, codes OIDC consommés
 * ou expirés, jetons rafraîchis/révoqués/expirés, livraisons d'alertes anciennes) ; jamais l'audit,
 * les opérations, les licences, les entitlements ni les jetons d'enrôlement.
 */
public final class RetentionPolicy {

    public enum Target {
        LOGIN_ATTEMPT("loginAttempts", "cc_operator_login_attempt"),
        OPERATOR_SESSION("operatorSessions", "cc_operator_session"),
        PORTAL_SESSION("portalSessions", "cc_portal_session"),
        OIDC_AUTH_CODE("oidcAuthCodes", "cc_oidc_auth_code"),
        OIDC_REFRESH_TOKEN("oidcRefreshTokens", "cc_oidc_refresh_token"),
        ALERT_DELIVERY("alertDeliveries", "cc_alert_delivery");

        private final String key;
        private final String table;

        Target(String key, String table) {
            this.key = key;
            this.table = table;
        }

        public String key() {
            return key;
        }

        public String table() {
            return table;
        }
    }

    private RetentionPolicy() {}

    public static Instant cutoff(Instant now, Duration retention) {
        return now.minus(retention);
    }

    public static long total(Map<String, Long> counts) {
        long sum = 0;
        for (long value : counts.values()) {
            sum += value;
        }
        return sum;
    }
}