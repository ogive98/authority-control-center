package com.authority.cc.licensing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.authority.cc.shared.crypto.CanonicalJson;
import com.authority.cc.shared.crypto.Ed25519Keys;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LicenseDocumentsTest {

    @Test
    void signsPayloadVerifiablyWithEnvelopeV1() {
        KeyPair pair = Ed25519Keys.generate();
        Map<String, Object> payload = LicenseDocuments.payload(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "Client Test",
                "pro",
                "PRO",
                Instant.parse("2026-12-17T10:00:00Z"),
                Instant.parse("2027-12-17T10:00:00Z"),
                14,
                3);
        LicenseDocuments.Signed signed = LicenseDocuments.sign(payload, "lic-test", pair.getPrivate());

        Map<String, Object> envelope = signed.document();
        assertEquals(1, envelope.get("v"));
        assertEquals("ed25519", envelope.get("alg"));
        assertEquals("lic-test", envelope.get("keyId"));
        String signature = (String) envelope.get("signature");
        byte[] signatureBytes = Base64.getUrlDecoder().decode(signature);
        byte[] canonicalPayload = CanonicalJson.of(payload).getBytes(StandardCharsets.UTF_8);

        assertTrue(Ed25519Keys.verify(pair.getPublic(), canonicalPayload, signatureBytes));
        assertFalse(Ed25519Keys.verify(pair.getPublic(), "{}".getBytes(StandardCharsets.UTF_8), signatureBytes));
        assertEquals(com.authority.cc.shared.crypto.Hashing.sha256Hex(CanonicalJson.of(payload)), signed.documentHash());
    }

    @Test
    void payloadContainsContractFieldsOnly() {
        Map<String, Object> payload = LicenseDocuments.payload(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "Client",
                "standard",
                "STARTER",
                Instant.parse("2026-12-17T10:00:00Z"),
                Instant.parse("2027-01-17T10:00:00Z"),
                0,
                1);
        assertEquals(
                java.util.Set.of(
                        "licenseId", "customerId", "customerName", "edition", "plan", "issuedAt", "expiresAt",
                        "graceDays", "licenseVersion"),
                payload.keySet());
        assertEquals("standard", payload.get("edition"));
    }
}
