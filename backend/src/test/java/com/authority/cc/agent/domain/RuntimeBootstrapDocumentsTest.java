package com.authority.cc.agent.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.authority.cc.shared.crypto.CanonicalJson;
import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.crypto.Hashing;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RuntimeBootstrapDocumentsTest {

    private static final UUID INSTALLATION_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID INSTANCE_ID = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID CUSTOMER_ID = UUID.fromString("00000000-0000-0000-0000-000000000003");
    private static final Instant ISSUED_AT = Instant.parse("2026-12-24T10:00:00Z");

    @Test
    void payloadCarriesBindingStatesAndDeadlines() {
        Map<String, Object> payload = RuntimeBootstrapDocuments.payload(
                INSTALLATION_ID,
                INSTANCE_ID,
                CUSTOMER_ID,
                "pro",
                "production",
                "ACTIVE",
                "ACTIVE",
                "licence-hash",
                "entitlement-hash",
                ISSUED_AT,
                ISSUED_AT.plusSeconds(900),
                ISSUED_AT.plusSeconds(86400));

        assertEquals(1, payload.get("bundleVersion"));
        assertEquals("authority-control-center", payload.get("issuer"));
        assertEquals(INSTALLATION_ID.toString(), payload.get("installationId"));
        assertEquals(INSTANCE_ID.toString(), payload.get("instanceId"));
        assertEquals(CUSTOMER_ID.toString(), payload.get("customerId"));
        assertEquals("pro", payload.get("edition"));
        assertEquals("production", payload.get("environment"));
        assertEquals("ACTIVE", payload.get("licenseState"));
        assertEquals("ACTIVE", payload.get("entitlementState"));
        assertEquals("licence-hash", payload.get("licenseDocumentHash"));
        assertEquals("entitlement-hash", payload.get("entitlementDocumentHash"));
        assertEquals("2026-12-24T10:00:00Z", payload.get("issuedAt"));
        assertEquals("2026-12-24T10:15:00Z", payload.get("refreshAfter"));
        assertEquals("2026-12-25T10:00:00Z", payload.get("offlineCacheUntil"));
    }

    @Test
    void absentDocumentsOmitHashes() {
        Map<String, Object> payload = RuntimeBootstrapDocuments.payload(
                INSTALLATION_ID,
                INSTANCE_ID,
                CUSTOMER_ID,
                "pro",
                "production",
                "NONE",
                "NONE",
                null,
                null,
                ISSUED_AT,
                ISSUED_AT.plusSeconds(900),
                ISSUED_AT.plusSeconds(86400));

        assertFalse(payload.containsKey("licenseDocumentHash"));
        assertFalse(payload.containsKey("entitlementDocumentHash"));
        assertNull(RuntimeBootstrapDocuments.documentHashOf(null));
    }

    @Test
    void signedEnvelopeVerifiesWithPublicKeyAndHashBindsPayload() {
        KeyPair pair = Ed25519Keys.generate();
        Map<String, Object> payload = RuntimeBootstrapDocuments.payload(
                INSTALLATION_ID,
                INSTANCE_ID,
                CUSTOMER_ID,
                "pro",
                "production",
                "ACTIVE",
                "ACTIVE",
                null,
                "entitlement-hash",
                ISSUED_AT,
                ISSUED_AT.plusSeconds(900),
                ISSUED_AT.plusSeconds(86400));

        RuntimeBootstrapDocuments.Signed signed =
                RuntimeBootstrapDocuments.sign(payload, "lic-test", pair.getPrivate());

        assertEquals(1, signed.document().get("v"));
        assertEquals("ed25519", signed.document().get("alg"));
        assertEquals("lic-test", signed.document().get("keyId"));
        assertEquals(Hashing.sha256Hex(CanonicalJson.of(payload)), signed.documentHash());
        byte[] signature = Base64.getUrlDecoder().decode((String) signed.document().get("signature"));
        assertTrue(Ed25519Keys.verify(
                pair.getPublic(),
                CanonicalJson.of(payload).getBytes(StandardCharsets.UTF_8),
                signature));
        assertEquals(signed.documentHash(), RuntimeBootstrapDocuments.documentHashOf(signed.document()));
    }

    @Test
    void documentHashOfRejectsDocumentWithoutPayload() {
        Map<String, Object> malformed = new LinkedHashMap<>();
        malformed.put("v", 1);
        assertThrows(IllegalArgumentException.class, () -> RuntimeBootstrapDocuments.documentHashOf(malformed));
    }
}
