package com.authority.cc.marketplace.domain;

import com.authority.cc.shared.crypto.CanonicalJson;
import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.crypto.Hashing;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/** Construction et signature Ed25519 du manifeste de version Marketplace (enveloppe v1, CC-ADR-018). */
public final class MarketplaceManifests {

    private MarketplaceManifests() {}

    public record Signed(Map<String, Object> document, String documentHash) {}

    public static Map<String, Object> payload(
            String listingCode,
            String listingName,
            String category,
            String publisherCode,
            String publisherKind,
            String version,
            String minAppVersion,
            String maxAppVersion,
            String artifactName,
            String artifactSha256,
            Long artifactSizeBytes,
            String releaseNotes,
            String editionCode,
            Instant publishedAt) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", "marketplace-version");
        payload.put("listingCode", listingCode);
        payload.put("listingName", listingName);
        payload.put("category", category);
        payload.put("publisherCode", publisherCode);
        payload.put("publisherKind", publisherKind);
        payload.put("version", version);
        payload.put("minAppVersion", minAppVersion);
        // Les clés optionnelles nulles sont omises : le document JSONB persisté ne porte pas de « null »,
        // la forme canonique signée doit donc être identique au document stocké et resservi.
        putIfPresent(payload, "maxAppVersion", maxAppVersion);
        payload.put("artifactName", artifactName);
        payload.put("artifactSha256", artifactSha256);
        putIfPresent(payload, "artifactSizeBytes", artifactSizeBytes);
        putIfPresent(payload, "releaseNotes", releaseNotes);
        putIfPresent(payload, "editionCode", editionCode);
        payload.put("publishedAt", publishedAt.toString());
        return payload;
    }

    private static void putIfPresent(Map<String, Object> payload, String key, Object value) {
        if (value != null) {
            payload.put(key, value);
        }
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
