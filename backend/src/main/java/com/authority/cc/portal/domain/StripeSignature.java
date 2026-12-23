package com.authority.cc.portal.domain;

import com.authority.cc.shared.crypto.Hashing;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Vérification d'une signature de webhook Stripe (en-tête Stripe-Signature : t=…,v1=…). */
public final class StripeSignature {

    private StripeSignature() {}

    public static boolean verify(byte[] payload, String header, String secret, Duration tolerance, Instant now) {
        if (payload == null || header == null || header.isBlank() || secret == null || secret.isBlank()) {
            return false;
        }
        long timestamp = -1;
        for (String part : header.split(",")) {
            String trimmed = part.trim();
            if (trimmed.startsWith("t=")) {
                try {
                    timestamp = Long.parseLong(trimmed.substring(2));
                } catch (NumberFormatException e) {
                    return false;
                }
            }
        }
        if (timestamp < 0) {
            return false;
        }
        long nowSeconds = now.getEpochSecond();
        long toleranceSeconds = tolerance == null ? 0 : tolerance.toSeconds();
        if (Math.abs(nowSeconds - timestamp) > toleranceSeconds) {
            return false;
        }
        String expected = sign(timestamp, payload, secret);
        byte[] expectedBytes = expected.getBytes(StandardCharsets.UTF_8);
        for (String part : header.split(",")) {
            String trimmed = part.trim();
            if (trimmed.startsWith("v1=")) {
                byte[] candidate = trimmed.substring(3).getBytes(StandardCharsets.UTF_8);
                if (Hashing.constantTimeEquals(
                        new String(expectedBytes, StandardCharsets.UTF_8),
                        new String(candidate, StandardCharsets.UTF_8))) {
                    return true;
                }
            }
        }
        return false;
    }

    public static String sign(long timestamp, byte[] payload, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            mac.update(payload);
            return Base64.getEncoder().encodeToString(mac.doFinal());
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }
}
