package com.authority.cc.metrics.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Règles pures du point de scrape Prometheus : jeton Bearer obligatoire, comparaison en temps constant. */
public final class MetricsRules {

    private MetricsRules() {}

    public static boolean bearerMatches(String configuredToken, String authorizationHeader) {
        if (configuredToken == null || configuredToken.isEmpty() || authorizationHeader == null) {
            return false;
        }
        String value = authorizationHeader.trim();
        if (value.length() < 7 || !value.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return false;
        }
        String provided = value.substring(7).trim();
        if (provided.isEmpty()) {
            return false;
        }
        return MessageDigest.isEqual(
                configuredToken.getBytes(StandardCharsets.UTF_8), provided.getBytes(StandardCharsets.UTF_8));
    }
}
