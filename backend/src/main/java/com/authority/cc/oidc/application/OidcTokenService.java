package com.authority.cc.oidc.application;

import com.authority.cc.licensing.application.SigningKeyService;
import com.authority.cc.licensing.application.SigningKeyService.PublicKeyHistoryItem;
import com.authority.cc.licensing.infrastructure.persistence.SigningKeyStore.SigningKeyRecord;
import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.crypto.Hashing;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** Signature et vérification EdDSA (Ed25519) des jetons OIDC, JWKS et enveloppes signées. */
@Service
public class OidcTokenService {

    private static final Base64.Encoder B64URL = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64URL_DECODER = Base64.getUrlDecoder();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final SigningKeyService signingKeys;
    private final ObjectMapper json;

    public OidcTokenService(SigningKeyService signingKeys, ObjectMapper json) {
        this.signingKeys = signingKeys;
        this.json = json;
    }

    public SignedJwt sign(Map<String, Object> claims) {
        SigningKeyRecord key = signingKeys.current();
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("alg", "EdDSA");
        header.put("typ", "JWT");
        header.put("kid", key.keyId());
        String encodedHeader = B64URL.encodeToString(json.writeValueAsString(header).getBytes(StandardCharsets.UTF_8));
        String encodedClaims = B64URL.encodeToString(json.writeValueAsString(claims).getBytes(StandardCharsets.UTF_8));
        String signingInput = encodedHeader + "." + encodedClaims;
        PrivateKey privateKey = Ed25519Keys.decodePrivateKey(key.privateKey());
        byte[] signature = Ed25519Keys.sign(privateKey, signingInput.getBytes(StandardCharsets.US_ASCII));
        return new SignedJwt(signingInput + "." + B64URL.encodeToString(signature), key.keyId());
    }

    public Optional<VerifiedJwt> verify(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String[] parts = token.trim().split("\\.");
        if (parts.length != 3) {
            return Optional.empty();
        }
        Map<String, Object> header;
        Map<String, Object> claims;
        byte[] signature;
        try {
            header = json.readValue(
                    new String(B64URL_DECODER.decode(parts[0]), StandardCharsets.UTF_8), MAP_TYPE);
            claims = json.readValue(
                    new String(B64URL_DECODER.decode(parts[1]), StandardCharsets.UTF_8), MAP_TYPE);
            signature = B64URL_DECODER.decode(parts[2]);
        } catch (Exception e) {
            return Optional.empty();
        }
        if (!"EdDSA".equals(header.get("alg")) || !(header.get("kid") instanceof String kid) || kid.isBlank()) {
            return Optional.empty();
        }
        Optional<PublicKeyHistoryItem> key = signingKeys.publicKeyHistory().stream()
                .filter(item -> kid.equals(item.keyId()))
                .findFirst();
        if (key.isEmpty()) {
            return Optional.empty();
        }
        PublicKey publicKey;
        try {
            publicKey = Ed25519Keys.decodePublicKey(key.get().publicKey());
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        String signingInput = parts[0] + "." + parts[1];
        boolean verified = Ed25519Keys.verify(
                publicKey, signingInput.getBytes(StandardCharsets.US_ASCII), signature);
        if (!verified) {
            return Optional.empty();
        }
        if (!validTimeClaims(claims, Instant.now())) {
            return Optional.empty();
        }
        return Optional.of(new VerifiedJwt(header, claims, kid));
    }

    public List<Map<String, Object>> jwks() {
        signingKeys.publicKeyInfo();
        List<Map<String, Object>> keys = new ArrayList<>();
        for (PublicKeyHistoryItem item : signingKeys.publicKeyHistory()) {
            Map<String, Object> jwk = new LinkedHashMap<>();
            jwk.put("kty", "OKP");
            jwk.put("crv", "Ed25519");
            jwk.put("x", rawPublicKeyX(item.publicKey()));
            jwk.put("kid", item.keyId());
            jwk.put("use", "sig");
            jwk.put("alg", "EdDSA");
            keys.add(jwk);
        }
        return keys;
    }

    public static String rawPublicKeyX(String spkiBase64) {
        byte[] der = Base64.getDecoder().decode(spkiBase64);
        if (der.length < 32) {
            throw new IllegalArgumentException("Invalid Ed25519 public key");
        }
        byte[] raw = new byte[32];
        System.arraycopy(der, der.length - 32, raw, 0, 32);
        return B64URL.encodeToString(raw);
    }

    private static boolean validTimeClaims(Map<String, Object> claims, Instant now) {
        Object exp = claims.get("exp");
        if (!(exp instanceof Number number)) {
            return false;
        }
        Instant expiresAt = Instant.ofEpochSecond(number.longValue());
        if (!now.isBefore(expiresAt)) {
            return false;
        }
        Object nbf = claims.get("nbf");
        return !(nbf instanceof Number notBefore)
                || !now.isBefore(Instant.ofEpochSecond(notBefore.longValue()));
    }

    public static String hashCode(String value) {
        return Hashing.sha256Hex(value);
    }

    public record SignedJwt(String token, String keyId) {}

    public record VerifiedJwt(Map<String, Object> header, Map<String, Object> claims, String keyId) {}
}
