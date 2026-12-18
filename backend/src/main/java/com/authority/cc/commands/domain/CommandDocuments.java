package com.authority.cc.commands.domain;

import com.authority.cc.shared.crypto.CanonicalJson;
import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.crypto.Hashing;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Construction et signature Ed25519 de l'enveloppe de commande (enveloppe v1, CC-ADR-012). */
public final class CommandDocuments {

    private CommandDocuments() {}

    public record Signed(Map<String, Object> document, String documentHash) {}

    public static Map<String, Object> payload(
            UUID commandId,
            UUID operationId,
            UUID agentId,
            UUID targetInstanceId,
            String commandType,
            int schemaVersion,
            Instant issuedAt,
            Instant expiresAt,
            String nonce,
            String idempotencyKey,
            Map<String, Object> parameters,
            Map<String, Object> policyContext) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("commandId", commandId.toString());
        payload.put("operationId", operationId.toString());
        payload.put("agentId", agentId.toString());
        payload.put("targetInstanceId", targetInstanceId.toString());
        payload.put("commandType", commandType);
        payload.put("schemaVersion", schemaVersion);
        payload.put("issuedAt", issuedAt.toString());
        payload.put("expiresAt", expiresAt.toString());
        payload.put("nonce", nonce);
        payload.put("idempotencyKey", idempotencyKey);
        payload.put("parameters", parameters);
        payload.put("policyContext", policyContext);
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
