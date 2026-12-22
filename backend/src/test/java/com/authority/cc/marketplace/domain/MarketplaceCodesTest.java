package com.authority.cc.marketplace.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.authority.cc.shared.crypto.Ed25519Keys;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.NamedParameterSpec;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MarketplaceCodesTest {

    @Test
    void comparesSemverIncludingPrerelease() {
        assertTrue(MarketplaceCodes.compareVersions("1.2.0", "1.1.9") > 0);
        assertEquals(0, MarketplaceCodes.compareVersions("2.0.0", "2.0.0"));
        assertTrue(MarketplaceCodes.compareVersions("1.0.0", "1.0.0-beta.2") > 0);
        assertTrue(MarketplaceCodes.compareVersions("1.0.0-beta.2", "1.0.0-beta.1") > 0);
        assertTrue(MarketplaceCodes.compareVersions("1.0.0-beta.10", "1.0.0-beta.2") > 0);
        assertTrue(MarketplaceCodes.compareVersions("1.0.0-rc.1", "1.0.0-beta.9") > 0);
        assertTrue(MarketplaceCodes.compareVersions("1.0.1", "1.0.0-rc.1") > 0);
        assertTrue(MarketplaceCodes.compareVersions("1.0.10", "1.0.2") > 0);
    }

    @Test
    void checksCompatibilityBounds() {
        assertTrue(MarketplaceCodes.isCompatible("1.2.0", null, "1.2.0"));
        assertTrue(MarketplaceCodes.isCompatible("1.2.0", "1.4.0", "1.4.0"));
        assertFalse(MarketplaceCodes.isCompatible("1.2.0", null, "1.1.9"));
        assertFalse(MarketplaceCodes.isCompatible("1.2.0", "1.4.0", "1.4.1"));
        assertFalse(MarketplaceCodes.isCompatible("1.2.0", "1.4.0", "1.9.0"));
    }

    @Test
    void validatesCodesVersionsAndHashes() {
        assertTrue(MarketplaceCodes.isValidCode("authority-connector-1"));
        assertFalse(MarketplaceCodes.isValidCode("A-upper"));
        assertFalse(MarketplaceCodes.isValidCode("x"));
        assertTrue(MarketplaceCodes.isValidVersion("1.0.0"));
        assertTrue(MarketplaceCodes.isValidVersion("10.20.30-rc.1"));
        assertFalse(MarketplaceCodes.isValidVersion("1.0"));
        assertFalse(MarketplaceCodes.isValidVersion("1.0.0-"));
        assertEquals("ab".repeat(32), MarketplaceCodes.normalizeHex("  " + "AB".repeat(32) + "  "));
        assertTrue(MarketplaceCodes.SHA256.matcher("a".repeat(64)).matches());
        assertFalse(MarketplaceCodes.SHA256.matcher("A".repeat(64)).matches());
    }

    @Test
    void signsManifestEnvelopeAndHash() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("Ed25519");
        generator.initialize(NamedParameterSpec.ED25519);
        KeyPair pair = generator.generateKeyPair();
        Map<String, Object> payload = MarketplaceManifests.payload(
                "crm-connector", "CRM Connector", "CONNECTOR", "authority", "OFFICIAL", "1.0.0", "1.0.0", null,
                "crm-connector-1.0.0.zip", "f".repeat(64), 1024L, "Notes", null, java.time.Instant.parse("2026-12-22T10:00:00Z"));
        MarketplaceManifests.Signed signed = MarketplaceManifests.sign(payload, "key-1", pair.getPrivate());
        assertFalse(payload.containsKey("maxAppVersion"));
        assertFalse(payload.containsKey("editionCode"));
        assertEquals(1024L, payload.get("artifactSizeBytes"));
        assertEquals("Notes", payload.get("releaseNotes"));
        assertEquals(1, signed.document().get("v"));
        assertEquals("ed25519", signed.document().get("alg"));
        assertEquals("key-1", signed.document().get("keyId"));
        assertEquals(64, signed.documentHash().length());
        assertTrue(signed.document().get("payload") instanceof LinkedHashMap);
        String signature = (String) signed.document().get("signature");
        assertTrue(signature.length() > 80);
        assertFalse(signature.contains("="));
    }
}
