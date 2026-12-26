package com.authority.cc.audit.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.authority.cc.shared.crypto.Ed25519Keys;
import java.security.KeyPair;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AuditAnchorTest {

    private static final UUID ANCHOR_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final Instant CREATED_AT = Instant.parse("2026-12-26T12:00:00.123456Z");
    private static final String HEAD_HASH = "a".repeat(64);

    @Test
    void canonicalMessageIsDeterministicAndOrdered() {
        String canonical = AuditAnchor.canonical(
                AuditAnchor.GENESIS, ANCHOR_ID, CREATED_AT, 42L, HEAD_HASH, 42L, "lic-0123456789abcdef");
        assertEquals(
                AuditAnchor.GENESIS
                        + "\n11111111-1111-1111-1111-111111111111"
                        + "\n2026-12-26T12:00:00.123456Z"
                        + "\n42\n" + HEAD_HASH + "\n42\nlic-0123456789abcdef",
                canonical);
        assertEquals(
                AuditAnchor.anchorHash(canonical),
                AuditAnchor.anchorHash(AuditAnchor.canonical(
                        AuditAnchor.GENESIS, ANCHOR_ID, CREATED_AT, 42L, HEAD_HASH, 42L, "lic-0123456789abcdef")));
        assertNotEquals(
                AuditAnchor.anchorHash(canonical),
                AuditAnchor.anchorHash(AuditAnchor.canonical(
                        AuditAnchor.GENESIS, ANCHOR_ID, CREATED_AT, 43L, HEAD_HASH, 43L, "lic-0123456789abcdef")));
    }

    @Test
    void signatureRoundTripAndTamperDetection() {
        KeyPair keys = Ed25519Keys.generate();
        String canonical = AuditAnchor.canonical(
                AuditAnchor.GENESIS, ANCHOR_ID, CREATED_AT, 42L, HEAD_HASH, 42L, "lic-0123456789abcdef");
        String signature = AuditAnchor.sign(keys.getPrivate(), canonical);
        assertTrue(AuditAnchor.verify(keys.getPublic(), canonical, signature));
        assertFalse(AuditAnchor.verify(keys.getPublic(), canonical.replace("\n42\n", "\n43\n"), signature));
        assertFalse(AuditAnchor.verify(Ed25519Keys.generate().getPublic(), canonical, signature));
        assertFalse(AuditAnchor.verify(keys.getPublic(), canonical, "not-base64!"));
    }
}
