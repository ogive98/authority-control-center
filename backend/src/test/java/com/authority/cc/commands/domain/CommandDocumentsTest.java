package com.authority.cc.commands.domain;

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
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CommandDocumentsTest {

    @Test
    void signsCommandEnvelopeVerifiably() {
        KeyPair pair = Ed25519Keys.generate();
        UUID commandId = UUID.randomUUID();
        Map<String, Object> payload = CommandDocuments.payload(
                commandId,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                "SYNC_NOW",
                1,
                Instant.parse("2026-12-18T10:00:00Z"),
                Instant.parse("2026-12-18T10:10:00Z"),
                "nonce-abc",
                "idem-1",
                Map.of("scope", "LICENSE"),
                Map.of("riskLevel", "L2"));
        CommandDocuments.Signed signed = CommandDocuments.sign(payload, "lic-test", pair.getPrivate());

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
        UUID commandId = UUID.randomUUID();
        UUID operationId = UUID.randomUUID();
        UUID agentId = UUID.randomUUID();
        UUID instanceId = UUID.randomUUID();
        Map<String, Object> payload = CommandDocuments.payload(
                commandId,
                operationId,
                agentId,
                instanceId,
                "COLLECT_TELEMETRY",
                1,
                Instant.parse("2026-12-18T10:00:00Z"),
                Instant.parse("2026-12-18T10:10:00Z"),
                "nonce-xyz",
                "idem-2",
                Map.of("includeMetrics", false),
                Map.of());
        assertEquals(
                Set.of(
                        "commandId",
                        "operationId",
                        "agentId",
                        "targetInstanceId",
                        "commandType",
                        "schemaVersion",
                        "issuedAt",
                        "expiresAt",
                        "nonce",
                        "idempotencyKey",
                        "parameters",
                        "policyContext"),
                payload.keySet());
        assertEquals(commandId.toString(), payload.get("commandId"));
        assertEquals(operationId.toString(), payload.get("operationId"));
        assertEquals(agentId.toString(), payload.get("agentId"));
        assertEquals(instanceId.toString(), payload.get("targetInstanceId"));
        assertEquals("COLLECT_TELEMETRY", payload.get("commandType"));
        assertEquals(1, payload.get("schemaVersion"));
        assertEquals("nonce-xyz", payload.get("nonce"));
        assertEquals("idem-2", payload.get("idempotencyKey"));
        assertEquals(Map.of("includeMetrics", false), payload.get("parameters"));
    }
}
