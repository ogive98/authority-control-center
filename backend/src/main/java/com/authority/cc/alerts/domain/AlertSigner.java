package com.authority.cc.alerts.domain;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Règles pures des canaux d'alerte : clé de déduplication et signature HMAC du webhook (CC-ADR-025). */
public final class AlertSigner {

    public static final String SIGNATURE_HEADER = "X-CC-Signature";
    public static final String TIMESTAMP_HEADER = "X-CC-Timestamp";
    public static final String ALERT_ID_HEADER = "X-CC-Alert-Id";
    public static final String SIGNATURE_PREFIX = "sha256=";

    private AlertSigner() {}

    public static String dedupeKey(String alertCode, String subjectId, String severity) {
        return (alertCode == null ? "" : alertCode.trim()) + ":"
                + (subjectId == null ? "" : subjectId.trim()) + ":"
                + (severity == null ? "" : severity.trim());
    }

    /** Signature HMAC-SHA256 hexadécimale de {@code timestamp + "." + body}, préfixée « sha256= ». */
    public static String sign(String secret, long timestampSeconds, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal((timestampSeconds + "." + body).getBytes(StandardCharsets.UTF_8));
            return SIGNATURE_PREFIX + HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    /** Comparaison en temps constant de deux jetons (scrape Prometheus). */
    public static boolean constantTimeEquals(String expected, String provided) {
        if (expected == null || provided == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), provided.getBytes(StandardCharsets.UTF_8));
    }
}
