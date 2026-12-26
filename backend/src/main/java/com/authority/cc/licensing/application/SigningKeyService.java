package com.authority.cc.licensing.application;

import com.authority.cc.licensing.domain.SigningKeyRotationPolicy;
import com.authority.cc.licensing.infrastructure.persistence.SigningKeyStore;
import com.authority.cc.licensing.infrastructure.persistence.SigningKeyStore.SigningKeyRecord;
import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.crypto.Hashing;
import com.authority.cc.shared.crypto.SigningKeyCrypto;
import java.security.KeyPair;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SigningKeyService {

    private final SigningKeyStore store;
    private final SigningKeyCrypto crypto;
    private final Duration maxAge;
    private final Duration expiryWarningWindow;
    private final Duration rotationOverlap;

    public SigningKeyService(
            SigningKeyStore store,
            SigningKeyCrypto crypto,
            @Value("${cc.signing-key.max-age:P90D}") Duration maxAge,
            @Value("${cc.signing-key.expiry-warning-window:P14D}") Duration expiryWarningWindow,
            @Value("${cc.signing-key.rotation-overlap:P7D}") Duration rotationOverlap) {
        this.store = store;
        this.crypto = crypto;
        this.maxAge = maxAge;
        this.expiryWarningWindow = expiryWarningWindow;
        this.rotationOverlap = rotationOverlap;
    }

    /** Clé active, clé privée déchiffrée en mémoire le temps de la signature. */
    @Transactional
    public synchronized SigningKeyRecord current() {
        SigningKeyRecord stored = activeOrGenerated();
        if (stored.privateKey() != null) {
            return stored;
        }
        return new SigningKeyRecord(
                stored.keyId(),
                stored.algorithm(),
                stored.publicKey(),
                crypto.decrypt(stored.privateKeyEnc()),
                null,
                stored.status(),
                stored.createdAt(),
                stored.retiredAt(),
                stored.retiredReason(),
                stored.overlapUntil());
    }

    /** Clé publique active, sans déchiffrement de la clé privée. */
    @Transactional
    public synchronized PublicKeyInfo publicKeyInfo() {
        SigningKeyRecord key = activeOrGenerated();
        return new PublicKeyInfo(key.algorithm(), key.keyId(), key.publicKey());
    }

    private SigningKeyRecord activeOrGenerated() {
        return store.findActive().orElseGet(this::generateAndStore);
    }

    /** Toutes les clés publiques, y compris les clés retirées (vérification des documents déjà signés). */
    public List<PublicKeyHistoryItem> publicKeyHistory() {
        List<PublicKeyHistoryItem> items = new ArrayList<>();
        for (SigningKeyRecord record : store.findAll()) {
            items.add(new PublicKeyHistoryItem(
                    record.keyId(),
                    record.algorithm(),
                    record.publicKey(),
                    record.status(),
                    record.createdAt(),
                    record.retiredAt(),
                    record.overlapUntil()));
        }
        return items;
    }

    /** Retire la clé active et en génère une nouvelle (CC-ADR-017) ; l'ancienne clé garde une fenêtre de chevauchement (L19). */
    @Transactional
    public synchronized Rotation rotate(String reason) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        SigningKeyRecord previous = store.findActive().orElse(null);
        Instant overlapUntil = previous == null ? null : now.plus(rotationOverlap);
        if (previous != null) {
            store.retire(previous.keyId(), reason, now, overlapUntil);
        }
        SigningKeyRecord next = generateAndStore();
        return new Rotation(previous == null ? null : previous.keyId(), next, overlapUntil);
    }

    /** Statut de rotation dérivé (L19, CC-ADR-029) : âge de la clé active, expiration et chevauchement courant. */
    @Transactional
    public synchronized RotationStatus rotationStatus() {
        SigningKeyRecord active = activeOrGenerated();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant expiresAt = active.createdAt().plus(maxAge);
        SigningKeyRotationPolicy.ExpiryState state =
                SigningKeyRotationPolicy.expiryState(active.createdAt(), now, maxAge, expiryWarningWindow);
        SigningKeyRecord lastRetired = store.findAll().stream()
                .filter(key -> "RETIRED".equals(key.status()) && key.retiredAt() != null)
                .max(Comparator.comparing(SigningKeyRecord::retiredAt))
                .orElse(null);
        OverlapStatus overlap = lastRetired == null || lastRetired.overlapUntil() == null
                ? null
                : new OverlapStatus(
                        lastRetired.keyId(),
                        lastRetired.retiredAt(),
                        lastRetired.overlapUntil(),
                        SigningKeyRotationPolicy.overlapActive(lastRetired.overlapUntil(), now));
        return new RotationStatus(
                now,
                new ActiveKeyStatus(
                        active.keyId(),
                        active.createdAt(),
                        Duration.between(active.createdAt(), now).toSeconds(),
                        expiresAt,
                        Duration.between(now, expiresAt).toSeconds(),
                        state.name()),
                maxAge.toSeconds(),
                expiryWarningWindow.toSeconds(),
                rotationOverlap.toSeconds(),
                overlap);
    }

    /**
     * Chiffre les clés encore en clair et rechiffre avec la clé maîtresse courante celles qui ont été chiffrées
     * avec la précédente (rotation de la clé maîtresse).
     */
    @Transactional
    public synchronized int protectKeysAtRest() {
        int protectedCount = 0;
        for (SigningKeyRecord record : store.findAll()) {
            if (record.privateKey() != null) {
                store.encryptPlaintext(record.keyId(), crypto.encrypt(record.privateKey()));
                protectedCount++;
            } else if (crypto.needsReEncrypt(record.privateKeyEnc())) {
                store.reEncrypt(record.keyId(), crypto.encrypt(crypto.decrypt(record.privateKeyEnc())));
                protectedCount++;
            }
        }
        return protectedCount;
    }

    /** Rotation de la clé maîtresse : rechiffre toutes les clés privées puis bascule la clé maîtresse courante. */
    @Transactional
    public synchronized int reencryptWithNewMasterKey(byte[] newMasterKey) {
        SigningKeyCrypto next = new SigningKeyCrypto(newMasterKey, List.of());
        int count = 0;
        for (SigningKeyRecord record : store.findAll()) {
            if (record.privateKey() != null) {
                store.encryptPlaintext(record.keyId(), next.encrypt(record.privateKey()));
                count++;
            } else if (record.privateKeyEnc() != null) {
                store.reEncrypt(record.keyId(), next.encrypt(crypto.decrypt(record.privateKeyEnc())));
                count++;
            }
        }
        crypto.rotate(newMasterKey);
        return count;
    }

    private SigningKeyRecord generateAndStore() {
        KeyPair pair = Ed25519Keys.generate();
        String publicKey = Ed25519Keys.encodePublicKey(pair.getPublic());
        String privateKey = Ed25519Keys.encodePrivateKey(pair.getPrivate());
        String keyId = "lic-" + Hashing.sha256Hex(publicKey).substring(0, 16);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        store.insertEncrypted(keyId, "ed25519", publicKey, crypto.encrypt(privateKey), now);
        return new SigningKeyRecord(keyId, "ed25519", publicKey, privateKey, null, "ACTIVE", now, null, null, null);
    }

    public record PublicKeyInfo(String algorithm, String keyId, String publicKey) {}

    public record PublicKeyHistoryItem(
            String keyId,
            String algorithm,
            String publicKey,
            String status,
            Instant createdAt,
            Instant retiredAt,
            Instant overlapUntil) {}

    public record Rotation(String previousKeyId, SigningKeyRecord next, Instant previousOverlapUntil) {}

    public record RotationStatus(
            Instant generatedAt,
            ActiveKeyStatus activeKey,
            long maxAgeSeconds,
            long expiryWarningWindowSeconds,
            long rotationOverlapSeconds,
            OverlapStatus overlap) {}

    public record ActiveKeyStatus(
            String keyId,
            Instant createdAt,
            long ageSeconds,
            Instant expiresAt,
            long expiresInSeconds,
            String state) {}

    public record OverlapStatus(String previousKeyId, Instant retiredAt, Instant overlapUntil, boolean active) {}
}
