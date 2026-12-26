package com.authority.cc.licensing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.authority.cc.licensing.application.SigningKeyService.PublicKeyInfo;
import com.authority.cc.licensing.infrastructure.persistence.SigningKeyStore;
import com.authority.cc.licensing.infrastructure.persistence.SigningKeyStore.SigningKeyRecord;
import com.authority.cc.shared.crypto.SigningKeyCrypto;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class SigningKeyServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");

    private final SigningKeyStore store = mock(SigningKeyStore.class);
    private final SigningKeyCrypto crypto = mock(SigningKeyCrypto.class);
    private final SigningKeyService service = new SigningKeyService(
            store, crypto, Duration.ofDays(90), Duration.ofDays(14), Duration.ofDays(7));

    private static SigningKeyRecord storedKey() {
        return new SigningKeyRecord(
                "lic-0123456789abcdef",
                "ed25519",
                "public-b64",
                null,
                "v1:encrypted",
                "ACTIVE",
                NOW,
                null,
                null,
                null);
    }

    @Test
    void publicKeyInfoUsesActiveKeyWithoutDecryptingPrivateKey() {
        when(store.findActive()).thenReturn(Optional.of(storedKey()));

        PublicKeyInfo info = service.publicKeyInfo();

        assertEquals("ed25519", info.algorithm());
        assertEquals("lic-0123456789abcdef", info.keyId());
        assertEquals("public-b64", info.publicKey());
        verifyNoInteractions(crypto);
    }

    @Test
    void currentDecryptsPrivateKeyOnDemand() {
        when(store.findActive()).thenReturn(Optional.of(storedKey()));
        when(crypto.decrypt("v1:encrypted")).thenReturn("private-b64");

        SigningKeyRecord key = service.current();

        assertEquals("private-b64", key.privateKey());
        assertNull(key.privateKeyEnc());
        verify(crypto).decrypt("v1:encrypted");
    }
}
