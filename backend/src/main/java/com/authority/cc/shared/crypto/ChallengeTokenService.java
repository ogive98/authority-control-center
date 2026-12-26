package com.authority.cc.shared.crypto;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public final class ChallengeTokenService {

    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private volatile byte[] key;
    private final Duration ttl;

    public ChallengeTokenService(byte[] key, Duration ttl) {
        if (key == null || key.length < 32) {
            throw new IllegalArgumentException("MFA challenge key must be at least 32 bytes");
        }
        if (ttl == null || ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("MFA challenge TTL must be positive");
        }
        this.key = key.clone();
        this.ttl = ttl;
    }

    /** Rotation immédiate : les défis émis avant la rotation ne sont plus acceptés. */
    public synchronized void rotate(byte[] newKey) {
        if (newKey == null || newKey.length < 32) {
            throw new IllegalArgumentException("MFA challenge key must be at least 32 bytes");
        }
        this.key = newKey.clone();
    }

    public long ttlSeconds() {
        return ttl.toSeconds();
    }

    public Duration ttl() {
        return ttl;
    }

    public String issue(UUID operatorId) {
        long expiresAt = Instant.now().plus(ttl).getEpochSecond();
        String nonce = Hashing.randomToken(12);
        String payload = operatorId + "." + expiresAt + "." + nonce;
        byte[] payloadBytes = payload.getBytes(StandardCharsets.UTF_8);
        return ENCODER.encodeToString(payloadBytes) + "." + ENCODER.encodeToString(hmac(payloadBytes, key));
    }

    public UUID verify(String token) {
        if (token == null) {
            throw new InvalidChallengeException("Missing challenge token");
        }
        String[] parts = token.split("\\.");
        if (parts.length != 2) {
            throw new InvalidChallengeException("Malformed challenge token");
        }
        byte[] payloadBytes;
        byte[] signature;
        try {
            payloadBytes = DECODER.decode(parts[0]);
            signature = DECODER.decode(parts[1]);
        } catch (IllegalArgumentException e) {
            throw new InvalidChallengeException("Malformed challenge token");
        }
        byte[] expected = hmac(payloadBytes, key);
        if (!MessageDigest.isEqual(expected, signature)) {
            throw new InvalidChallengeException("Invalid challenge signature");
        }
        String payload = new String(payloadBytes, StandardCharsets.UTF_8);
        String[] fields = payload.split("\\.");
        if (fields.length != 3) {
            throw new InvalidChallengeException("Malformed challenge payload");
        }
        try {
            UUID operatorId = UUID.fromString(fields[0]);
            long expiresAt = Long.parseLong(fields[1]);
            if (Instant.now().getEpochSecond() > expiresAt) {
                throw new InvalidChallengeException("Challenge expired");
            }
            if (fields[2].isBlank()) {
                throw new InvalidChallengeException("Malformed challenge payload");
            }
            return operatorId;
        } catch (NumberFormatException e) {
            throw new InvalidChallengeException("Malformed challenge payload");
        }
    }

    private byte[] hmac(byte[] payload, byte[] keyBytes) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(keyBytes, "HmacSHA256"));
            return mac.doFinal(payload);
        } catch (Exception e) {
            throw new IllegalStateException("Challenge signing failed", e);
        }
    }

    public static class InvalidChallengeException extends RuntimeException {
        public InvalidChallengeException(String message) {
            super(message);
        }
    }
}
