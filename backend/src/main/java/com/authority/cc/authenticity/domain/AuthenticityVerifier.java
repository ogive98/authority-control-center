package com.authority.cc.authenticity.domain;

import com.authority.cc.licensing.domain.LicenseState;
import com.authority.cc.shared.crypto.CanonicalJson;
import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.crypto.Hashing;
import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/** Vérification pure des enveloppes signées Ed25519 (licences, releases, marketplace, entitlements). */
public final class AuthenticityVerifier {

    public static final String STATE_VALID = "VALID";
    public static final String STATE_GRACE = "GRACE";
    public static final String STATE_EXPIRED = "EXPIRED";
    public static final String STATE_REVOKED = "REVOKED";
    public static final String STATE_INVALID_SIGNATURE = "INVALID_SIGNATURE";
    public static final String STATE_UNKNOWN_KEY = "UNKNOWN_KEY";
    public static final String STATE_INVALID_DOCUMENT = "INVALID_DOCUMENT";

    private AuthenticityVerifier() {}

    public static SignatureCheck checkEnvelope(Map<String, Object> envelope, List<KeyMaterial> keys) {
        if (envelope == null) {
            return SignatureCheck.invalid(STATE_INVALID_DOCUMENT, "Signed envelope is required");
        }
        Object version = envelope.get("v");
        if (!(version instanceof Number number) || number.intValue() != 1) {
            return SignatureCheck.invalid(STATE_INVALID_DOCUMENT, "Unsupported envelope version");
        }
        if (!"ed25519".equals(envelope.get("alg"))) {
            return SignatureCheck.invalid(STATE_INVALID_DOCUMENT, "Unsupported signature algorithm");
        }
        if (!(envelope.get("keyId") instanceof String keyId) || keyId.isBlank()) {
            return SignatureCheck.invalid(STATE_INVALID_DOCUMENT, "keyId is required");
        }
        Object rawPayload = envelope.get("payload");
        if (!(rawPayload instanceof Map<?, ?> payloadMap)) {
            return SignatureCheck.invalid(STATE_INVALID_DOCUMENT, "payload object is required");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = (Map<String, Object>) payloadMap;
        if (!(envelope.get("signature") instanceof String signatureText) || signatureText.isBlank()) {
            return SignatureCheck.invalid(STATE_INVALID_DOCUMENT, "signature is required");
        }
        byte[] signature;
        try {
            signature = Base64.getUrlDecoder().decode(signatureText);
        } catch (IllegalArgumentException e) {
            return SignatureCheck.invalid(STATE_INVALID_DOCUMENT, "signature is not base64url");
        }
        String canonical = CanonicalJson.of(payload);
        String payloadHash = Hashing.sha256Hex(canonical);
        KeyMaterial key = keys.stream()
                .filter(item -> keyId.equals(item.keyId()))
                .findFirst()
                .orElse(null);
        if (key == null) {
            return new SignatureCheck(
                    false, STATE_UNKNOWN_KEY, keyId, "UNKNOWN", payload, payloadHash, "Unknown signing key");
        }
        boolean valid;
        try {
            PublicKey publicKey = Ed25519Keys.decodePublicKey(key.publicKey());
            valid = Ed25519Keys.verify(
                    publicKey, canonical.getBytes(StandardCharsets.UTF_8), signature);
        } catch (IllegalArgumentException e) {
            valid = false;
        }
        return new SignatureCheck(
                valid,
                valid ? null : STATE_INVALID_SIGNATURE,
                keyId,
                key.status(),
                payload,
                payloadHash,
                valid ? null : "Signature verification failed");
    }

    public static String deriveState(
            SignatureCheck check, LicenseState licenseState, Instant now) {
        if (check.state() != null) {
            return check.state();
        }
        if (licenseState != null) {
            return switch (licenseState) {
                case ACTIVE -> STATE_VALID;
                case GRACE -> STATE_GRACE;
                case EXPIRED -> STATE_EXPIRED;
                case REVOKED -> STATE_REVOKED;
                case NONE -> STATE_EXPIRED;
            };
        }
        Object expiresValue = check.payload().get("expiresAt");
        if (!(expiresValue instanceof String expiresText) || expiresText.isBlank()) {
            return STATE_VALID;
        }
        Instant expiresAt;
        try {
            expiresAt = Instant.parse(expiresText);
        } catch (DateTimeParseException e) {
            return STATE_INVALID_DOCUMENT;
        }
        if (!now.isAfter(expiresAt)) {
            return STATE_VALID;
        }
        int graceDays = 0;
        Object graceValue = check.payload().get("graceDays");
        if (graceValue instanceof Number number && number.intValue() >= 0) {
            graceDays = Math.min(number.intValue(), 365);
        }
        Instant graceEnd = expiresAt.plus(Duration.ofDays(graceDays));
        return now.isAfter(graceEnd) ? STATE_EXPIRED : STATE_GRACE;
    }

    public static int graceDaysOf(Map<String, Object> payload) {
        Object graceValue = payload == null ? null : payload.get("graceDays");
        if (graceValue instanceof Number number && number.intValue() >= 0) {
            return Math.min(number.intValue(), 365);
        }
        return 0;
    }

    public record KeyMaterial(String keyId, String status, String publicKey) {}

    public record SignatureCheck(
            boolean signatureValid,
            String state,
            String keyId,
            String keyStatus,
            Map<String, Object> payload,
            String payloadHash,
            String error) {
        static SignatureCheck invalid(String state, String error) {
            return new SignatureCheck(false, state, null, null, Map.of(), null, error);
        }
    }
}
