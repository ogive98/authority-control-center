package com.authority.cc.entitlements.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.authority.cc.shared.crypto.CanonicalJson;
import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.crypto.Hashing;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EntitlementDocumentsTest {

    @Test
    void signsPayloadVerifiablyWithEnvelopeV1() {
        KeyPair pair = Ed25519Keys.generate();
        Map<String, Object> payload = EntitlementDocuments.payload(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                List.of("accounting", "invoicing"),
                Map.of("max_users", 25L),
                Instant.parse("2026-12-18T10:00:00Z"),
                Instant.parse("2027-12-18T10:00:00Z"),
                2);
        EntitlementDocuments.Signed signed = EntitlementDocuments.sign(payload, "lic-test", pair.getPrivate());

        Map<String, Object> envelope = signed.document();
        assertEquals(1, envelope.get("v"));
        assertEquals("ed25519", envelope.get("alg"));
        assertEquals("lic-test", envelope.get("keyId"));
        byte[] signatureBytes = Base64.getUrlDecoder().decode((String) envelope.get("signature"));
        byte[] canonicalPayload = CanonicalJson.of(payload).getBytes(StandardCharsets.UTF_8);

        assertTrue(Ed25519Keys.verify(pair.getPublic(), canonicalPayload, signatureBytes));
        assertFalse(Ed25519Keys.verify(pair.getPublic(), "{}".getBytes(StandardCharsets.UTF_8), signatureBytes));
        assertEquals(Hashing.sha256Hex(CanonicalJson.of(payload)), signed.documentHash());
    }

    @Test
    void payloadContainsContractFieldsOnly() {
        UUID assignmentId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID instanceId = UUID.randomUUID();
        Map<String, Object> payload = EntitlementDocuments.payload(
                assignmentId,
                customerId,
                instanceId,
                List.of("billing"),
                Map.of("seats", 10L),
                Instant.parse("2026-12-18T10:00:00Z"),
                Instant.parse("2027-01-18T10:00:00Z"),
                1);
        assertEquals(
                Set.of(
                        "assignmentId", "customerId", "instanceId", "modules", "limits", "effectiveFrom", "expiresAt",
                        "assignmentVersion"),
                payload.keySet());
        assertEquals(assignmentId.toString(), payload.get("assignmentId"));
        assertEquals(customerId.toString(), payload.get("customerId"));
        assertEquals(instanceId.toString(), payload.get("instanceId"));
        assertEquals(List.of("billing"), payload.get("modules"));
        assertEquals(Map.of("seats", 10L), payload.get("limits"));
        assertEquals(1, payload.get("assignmentVersion"));
    }
}
