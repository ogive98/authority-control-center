package com.authority.cc.licensing.application;

import com.authority.cc.licensing.infrastructure.persistence.SigningKeyStore;
import com.authority.cc.licensing.infrastructure.persistence.SigningKeyStore.SigningKeyRecord;
import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.crypto.Hashing;
import java.security.KeyPair;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SigningKeyService {

    private final SigningKeyStore store;

    public SigningKeyService(SigningKeyStore store) {
        this.store = store;
    }

    @Transactional
    public synchronized SigningKeyRecord current() {
        return store.findActive().orElseGet(this::generateAndStore);
    }

    public PublicKeyInfo publicKeyInfo() {
        SigningKeyRecord key = current();
        return new PublicKeyInfo(key.algorithm(), key.keyId(), key.publicKey());
    }

    public record PublicKeyInfo(String algorithm, String keyId, String publicKey) {}

    private SigningKeyRecord generateAndStore() {
        KeyPair pair = Ed25519Keys.generate();
        String publicKey = Ed25519Keys.encodePublicKey(pair.getPublic());
        String privateKey = Ed25519Keys.encodePrivateKey(pair.getPrivate());
        String keyId = "lic-" + Hashing.sha256Hex(publicKey).substring(0, 16);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        store.insert(keyId, "ed25519", publicKey, privateKey, now);
        return new SigningKeyRecord(keyId, "ed25519", publicKey, privateKey, "ACTIVE", now);
    }
}
