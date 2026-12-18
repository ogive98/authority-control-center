package com.authority.cc.licensing.domain;

import com.authority.cc.shared.crypto.CanonicalJson;
import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.crypto.Hashing;
import java.security.PrivateKey;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Construction et signature Ed25519 du document de licence (enveloppe v1, ADR-0003). */
public final class LicenseDocuments {

    private LicenseDocuments() {}

    public record Signed(Map<String, Object> document, String documentHash) {}

    public static Map<String, Object> payload(
            UUID licenseId,
            UUID customerId,
            String customerName,
            String edition,
            String plan,
            Instant issuedAt,
            Instant expiresAt,
            int graceDays,
            int licenseVersion) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("licenseId", licenseId.toString());
        payload.put("customerId", customerId.toString());
        payload.put("customerName", customerName);
        payload.put("edition", edition);
        payload.put("plan", plan);
        payload.put("issuedAt", issuedAt.toString());
        payload.put("expiresAt", expiresAt.toString());
        payload.put("graceDays", graceDays);
        payload.put("licenseVersion", licenseVersion);
        return payload;
    }

    public static Signed sign(Map<String, Object> payload, String keyId, PrivateKey privateKey) {
        String canonical = CanonicalJson.of(payload);
        byte[] signature = Ed25519Keys.sign(privateKey, canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("v", 1);
        envelope.put("alg", "ed25519");
        envelope.put("keyId", keyId);
        envelope.put("payload", payload);
        envelope.put("signature", Base64.getUrlEncoder().withoutPadding().encodeToString(signature));
        return new Signed(envelope, Hashing.sha256Hex(canonical));
    }
}
