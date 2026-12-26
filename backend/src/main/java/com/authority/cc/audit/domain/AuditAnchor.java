package com.authority.cc.audit.domain;

import com.authority.cc.shared.audit.AuditHasher;
import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.crypto.Hashing;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

/** Message canonique, empreinte et signature d'une ancre de journal d'audit (L21, CC-ADR-031). */
public final class AuditAnchor {

    public static final String GENESIS = AuditHasher.GENESIS;
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private AuditAnchor() {}

    public static String canonical(
            String prevAnchorHash,
            UUID anchorId,
            Instant createdAt,
            long headSequence,
            String headHash,
            long eventCount,
            String keyId) {
        return String.join(
                "\n",
                nvl(prevAnchorHash),
                anchorId.toString(),
                createdAt.toString(),
                Long.toString(headSequence),
                nvl(headHash),
                Long.toString(eventCount),
                nvl(keyId));
    }

    public static String anchorHash(String canonical) {
        return Hashing.sha256Hex(canonical);
    }

    public static String sign(PrivateKey key, String canonical) {
        return ENCODER.encodeToString(Ed25519Keys.sign(key, canonical.getBytes(StandardCharsets.UTF_8)));
    }

    public static boolean verify(PublicKey key, String canonical, String signature) {
        try {
            byte[] bytes = DECODER.decode(signature);
            return Ed25519Keys.verify(key, canonical.getBytes(StandardCharsets.UTF_8), bytes);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String nvl(String value) {
        return value == null ? "" : value;
    }
}
