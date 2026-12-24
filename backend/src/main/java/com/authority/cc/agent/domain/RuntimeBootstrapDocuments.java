package com.authority.cc.agent.domain;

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

/** Construction et signature Ed25519 du bundle de démarrage runtime (enveloppe v1, CC-ADR-026). */
public final class RuntimeBootstrapDocuments {

    private RuntimeBootstrapDocuments() {}

    public record Signed(Map<String, Object> document, String documentHash) {}

    public static Map<String, Object> payload(
            UUID installationId,
            UUID instanceId,
            UUID customerId,
            String edition,
            String environment,
            String licenseState,
            String entitlementState,
            String licenseDocumentHash,
            String entitlementDocumentHash,
            Instant issuedAt,
            Instant refreshAfter,
            Instant offlineCacheUntil) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("bundleVersion", 1);
        payload.put("issuer", "authority-control-center");
        payload.put("installationId", installationId.toString());
        payload.put("instanceId", instanceId.toString());
        payload.put("customerId", customerId.toString());
        payload.put("edition", edition);
        payload.put("environment", environment);
        payload.put("licenseState", licenseState);
        payload.put("entitlementState", entitlementState);
        if (licenseDocumentHash != null) {
            payload.put("licenseDocumentHash", licenseDocumentHash);
        }
        if (entitlementDocumentHash != null) {
            payload.put("entitlementDocumentHash", entitlementDocumentHash);
        }
        payload.put("issuedAt", issuedAt.toString());
        payload.put("refreshAfter", refreshAfter.toString());
        payload.put("offlineCacheUntil", offlineCacheUntil.toString());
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

    public static String documentHashOf(Map<String, Object> signedDocument) {
        if (signedDocument == null) {
            return null;
        }
        Object payload = signedDocument.get("payload");
        if (!(payload instanceof Map<?, ?>)) {
            throw new IllegalArgumentException("Signed document payload is missing");
        }
        return Hashing.sha256Hex(CanonicalJson.of(payload));
    }
}
