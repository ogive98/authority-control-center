package com.authority.cc.authenticity.application;

import com.authority.cc.authenticity.domain.AuthenticityVerifier;
import com.authority.cc.authenticity.domain.AuthenticityVerifier.KeyMaterial;
import com.authority.cc.authenticity.domain.AuthenticityVerifier.SignatureCheck;
import com.authority.cc.licensing.application.SigningKeyService;
import com.authority.cc.licensing.application.SigningKeyService.PublicKeyHistoryItem;
import com.authority.cc.licensing.domain.License;
import com.authority.cc.licensing.domain.LicenseState;
import com.authority.cc.licensing.infrastructure.persistence.LicenseStore;
import com.authority.cc.licensing.infrastructure.persistence.SigningKeyStore.SigningKeyRecord;
import com.authority.cc.shared.crypto.CanonicalJson;
import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.error.ApiException;
import java.security.PrivateKey;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Vérifie l'authenticité d'un document signé et émet une attestation signée pour cache hors ligne. */
@Service
public class AuthenticityService {

    private final SigningKeyService signingKeys;
    private final LicenseStore licenses;
    private final Duration offlineCacheTtl;

    public AuthenticityService(
            SigningKeyService signingKeys,
            LicenseStore licenses,
            @Value("${cc.authenticity.offline-cache-ttl:PT24H}") Duration offlineCacheTtl) {
        this.signingKeys = signingKeys;
        this.licenses = licenses;
        this.offlineCacheTtl = offlineCacheTtl;
    }

    public Verification verify(Map<String, Object> envelope) {
        if (envelope == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "envelope is required");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        signingKeys.publicKeyInfo();
        List<KeyMaterial> keys = signingKeys.publicKeyHistory().stream()
                .map(AuthenticityService::material)
                .toList();
        SignatureCheck check = AuthenticityVerifier.checkEnvelope(envelope, keys);
        if (check.payloadHash() == null) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", check.error() == null
                            ? "Invalid signed envelope"
                            : check.error());
        }
        LicenseState licenseState = licenseStateOf(check.payload(), now).orElse(null);
        String state = AuthenticityVerifier.deriveState(check, licenseState, now);
        boolean valid = check.signatureValid()
                && (AuthenticityVerifier.STATE_VALID.equals(state) || AuthenticityVerifier.STATE_GRACE.equals(state));
        Instant offlineCacheUntil = now.plus(offlineCacheTtl);
        int graceDays = AuthenticityVerifier.graceDaysOf(check.payload());

        Map<String, Object> assertionPayload = new LinkedHashMap<>();
        assertionPayload.put("assertionVersion", 1);
        assertionPayload.put("issuer", "authority-control-center");
        assertionPayload.put("subjectHash", check.payloadHash());
        assertionPayload.put("state", state);
        assertionPayload.put("keyId", check.keyId());
        assertionPayload.put("verifiedAt", now.toString());
        assertionPayload.put("offlineCacheUntil", offlineCacheUntil.toString());
        Map<String, Object> assertion = signEnvelope(assertionPayload);

        return new Verification(
                valid,
                check.signatureValid(),
                state,
                check.keyId(),
                check.keyStatus(),
                check.payloadHash(),
                graceDays,
                now,
                offlineCacheUntil,
                check.error(),
                assertion);
    }

    private Optional<LicenseState> licenseStateOf(Map<String, Object> payload, Instant now) {
        Object raw = payload.get("licenseId");
        if (!(raw instanceof String text) || text.isBlank()) {
            return Optional.empty();
        }
        try {
            UUID licenseId = UUID.fromString(text);
            Optional<License> found = licenses.findById(licenseId);
            if (found.isEmpty()) {
                return Optional.empty();
            }
            License license = found.get();
            return Optional.of(LicenseState.derive(
                    true, license.isRevoked(), license.expiresAt(), license.graceDays(), now));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private Map<String, Object> signEnvelope(Map<String, Object> payload) {
        SigningKeyRecord key = signingKeys.current();
        String canonical = CanonicalJson.of(payload);
        PrivateKey privateKey = Ed25519Keys.decodePrivateKey(key.privateKey());
        byte[] signature = Ed25519Keys.sign(privateKey, canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("v", 1);
        envelope.put("alg", "ed25519");
        envelope.put("keyId", key.keyId());
        envelope.put("payload", payload);
        envelope.put("signature", Base64.getUrlEncoder().withoutPadding().encodeToString(signature));
        return envelope;
    }

    private static KeyMaterial material(PublicKeyHistoryItem item) {
        return new KeyMaterial(item.keyId(), item.status(), item.publicKey());
    }

    public record Verification(
            boolean valid,
            boolean signatureValid,
            String state,
            String keyId,
            String keyStatus,
            String payloadHash,
            int graceDays,
            Instant verifiedAt,
            Instant offlineCacheUntil,
            String error,
            Map<String, Object> assertion) {}
}
