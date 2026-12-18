package com.authority.cc.entitlements.domain;

import com.authority.cc.shared.crypto.CanonicalJson;
import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.crypto.Hashing;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Construction et signature Ed25519 du document d'entitlement (enveloppe v1, CC-ADR-004 / CC-ADR-011). */
public final class EntitlementDocuments {

    private EntitlementDocuments() {}

    public record Signed(Map<String, Object> document, String documentHash) {}

    public static Map<String, Object> payload(
            UUID assignmentId,
            UUID customerId,
            UUID instanceId,
            List<String> modules,
            Map<String, Long> limits,
            Instant effectiveFrom,
            Instant expiresAt,
            int assignmentVersion) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("assignmentId", assignmentId.toString());
        payload.put("customerId", customerId.toString());
        payload.put("instanceId", instanceId.toString());
        payload.put("modules", List.copyOf(modules));
        payload.put("limits", new LinkedHashMap<>(limits));
        payload.put("effectiveFrom", effectiveFrom.toString());
        payload.put("expiresAt", expiresAt.toString());
        payload.put("assignmentVersion", assignmentVersion);
        return payload;
    }

    public static Signed sign(Map<String, Object> payload, String keyId, PrivateKey privateKey) {
        String canonical = CanonicalJson.of(payload);
        byte[] signature = Ed25519Keys.sign(privateKey, canonical.getBytes(StandardCharsets.UTF_8));
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("v", 1);
        envelope.put("alg", "ed25519");
        envelope.put("keyId", keyId);
        envelope.put("payload", payload);
        envelope.put("signature", Base64.getUrlEncoder().withoutPadding().encodeToString(signature));
        return new Signed(envelope, Hashing.sha256Hex(canonical));
    }
}
