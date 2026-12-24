package com.authority.cc.authenticity.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.authority.cc.authenticity.domain.AuthenticityVerifier.KeyMaterial;
import com.authority.cc.authenticity.domain.AuthenticityVerifier.SignatureCheck;
import com.authority.cc.licensing.domain.LicenseState;
import com.authority.cc.shared.crypto.CanonicalJson;
import com.authority.cc.shared.crypto.Ed25519Keys;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AuthenticityVerifierTest {

    private static final Instant NOW = Instant.parse("2026-12-24T10:00:00Z");

    private static KeyPair keyPair() {
        return Ed25519Keys.generate();
    }

    private static Map<String, Object> sign(Map<String, Object> payload, KeyPair pair, String keyId) {
        String canonical = CanonicalJson.of(payload);
        byte[] signature = Ed25519Keys.sign(
                pair.getPrivate(), canonical.getBytes(StandardCharsets.UTF_8));
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("v", 1);
        envelope.put("alg", "ed25519");
        envelope.put("keyId", keyId);
        envelope.put("payload", payload);
        envelope.put("signature", Base64.getUrlEncoder().withoutPadding().encodeToString(signature));
        return envelope;
    }

    private static Map<String, Object> payload(Instant expiresAt, int graceDays) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("licenseId", "11111111-1111-1111-1111-111111111111");
        payload.put("edition", "pro");
        payload.put("expiresAt", expiresAt.toString());
        payload.put("graceDays", graceDays);
        return payload;
    }

    @Test
    void verifiesValidEnvelopeAndRejectsTampering() {
        KeyPair pair = keyPair();
        List<KeyMaterial> keys = List.of(
                new KeyMaterial("lic-test", "ACTIVE", Ed25519Keys.encodePublicKey(pair.getPublic())));
        Map<String, Object> payload = payload(NOW.plus(Duration.ofDays(10)), 3);
        Map<String, Object> envelope = sign(payload, pair, "lic-test");

        SignatureCheck check = AuthenticityVerifier.checkEnvelope(envelope, keys);
        assertTrue(check.signatureValid());
        assertEquals("ACTIVE", check.keyStatus());
        assertNotNull(check.payloadHash());
        assertEquals(AuthenticityVerifier.STATE_VALID, AuthenticityVerifier.deriveState(check, null, NOW));

        @SuppressWarnings("unchecked")
        Map<String, Object> tamperedPayload = new LinkedHashMap<>((Map<String, Object>) envelope.get("payload"));
        tamperedPayload.put("edition", "classic");
        Map<String, Object> tampered = new LinkedHashMap<>(envelope);
        tampered.put("payload", tamperedPayload);
        SignatureCheck bad = AuthenticityVerifier.checkEnvelope(tampered, keys);
        assertFalse(bad.signatureValid());
        assertEquals(AuthenticityVerifier.STATE_INVALID_SIGNATURE, AuthenticityVerifier.deriveState(bad, null, NOW));
    }

    @Test
    void unknownKeyAndRetiredKeyHandling() {
        KeyPair pair = keyPair();
        Map<String, Object> envelope = sign(payload(NOW.plus(Duration.ofDays(1)), 0), pair, "lic-unknown");
        SignatureCheck unknown = AuthenticityVerifier.checkEnvelope(
                envelope, List.of(new KeyMaterial("lic-other", "ACTIVE", Ed25519Keys.encodePublicKey(pair.getPublic()))));
        assertFalse(unknown.signatureValid());
        assertEquals("UNKNOWN", unknown.keyStatus());
        assertEquals(AuthenticityVerifier.STATE_UNKNOWN_KEY, AuthenticityVerifier.deriveState(unknown, null, NOW));

        SignatureCheck retired = AuthenticityVerifier.checkEnvelope(
                envelope, List.of(new KeyMaterial("lic-unknown", "RETIRED", Ed25519Keys.encodePublicKey(pair.getPublic()))));
        assertTrue(retired.signatureValid());
        assertEquals("RETIRED", retired.keyStatus());
    }

    @Test
    void derivesGraceExpiredAndDatabaseStates() {
        KeyPair pair = keyPair();
        List<KeyMaterial> keys = List.of(
                new KeyMaterial("lic-test", "ACTIVE", Ed25519Keys.encodePublicKey(pair.getPublic())));
        Instant expired = NOW.minus(Duration.ofDays(2));

        SignatureCheck licenseCheck = AuthenticityVerifier.checkEnvelope(
                sign(payload(expired, 7), pair, "lic-test"), keys);
        assertEquals(AuthenticityVerifier.STATE_GRACE, AuthenticityVerifier.deriveState(licenseCheck, null, NOW));
        assertEquals(
                AuthenticityVerifier.STATE_EXPIRED,
                AuthenticityVerifier.deriveState(licenseCheck, null, NOW.plus(Duration.ofDays(6))));
        assertEquals(
                AuthenticityVerifier.STATE_REVOKED,
                AuthenticityVerifier.deriveState(licenseCheck, LicenseState.REVOKED, NOW));
        assertEquals(
                AuthenticityVerifier.STATE_VALID,
                AuthenticityVerifier.deriveState(licenseCheck, LicenseState.ACTIVE, NOW));
        assertEquals(
                AuthenticityVerifier.STATE_EXPIRED,
                AuthenticityVerifier.deriveState(licenseCheck, LicenseState.NONE, NOW));
    }

    @Test
    void rejectsMalformedEnvelopes() {
        SignatureCheck missing = AuthenticityVerifier.checkEnvelope(null, List.of());
        assertEquals(AuthenticityVerifier.STATE_INVALID_DOCUMENT, missing.state());
        SignatureCheck wrongAlg = AuthenticityVerifier.checkEnvelope(
                Map.of("v", 1, "alg", "rsa", "keyId", "k", "payload", Map.of(), "signature", "abc"), List.of());
        assertEquals(AuthenticityVerifier.STATE_INVALID_DOCUMENT, wrongAlg.state());
    }
}
