package com.authority.cc.identity.application;

import com.authority.cc.identity.domain.Operator;
import com.authority.cc.identity.infrastructure.persistence.OperatorStore;
import com.authority.cc.shared.crypto.MfaCrypto;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Rechiffre les secrets TOTP protégés par la clé MFA précédente après rotation (CC-ADR-017). */
@Service
public class MfaSecretRotationService {

    private final OperatorStore store;
    private final MfaCrypto mfaCrypto;

    public MfaSecretRotationService(OperatorStore store, MfaCrypto mfaCrypto) {
        this.store = store;
        this.mfaCrypto = mfaCrypto;
    }

    /** Rotation de clé : rechiffre tous les secrets TOTP avec la nouvelle clé puis bascule la clé courante. */
    @Transactional
    public synchronized int rotateToNewKey(byte[] newKey) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        MfaCrypto next = new MfaCrypto(newKey);
        int count = 0;
        for (Operator operator : store.findAll()) {
            if (operator.totpSecretEnc() == null) {
                continue;
            }
            String reEncrypted = next.encrypt(mfaCrypto.decrypt(operator.totpSecretEnc()));
            store.updateTotpSecret(operator.id(), reEncrypted, now);
            count++;
        }
        mfaCrypto.rotate(newKey);
        return count;
    }

    @Transactional
    public synchronized int reEncryptStoredSecrets() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        int count = 0;
        for (Operator operator : store.findAll()) {
            if (mfaCrypto.needsReEncrypt(operator.totpSecretEnc())) {
                String reEncrypted = mfaCrypto.encrypt(mfaCrypto.decrypt(operator.totpSecretEnc()));
                store.updateTotpSecret(operator.id(), reEncrypted, now);
                count++;
            }
        }
        return count;
    }
}
