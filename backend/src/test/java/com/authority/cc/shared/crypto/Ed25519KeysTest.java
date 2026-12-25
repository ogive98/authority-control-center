package com.authority.cc.shared.crypto;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import org.junit.jupiter.api.Test;

class Ed25519KeysTest {

    @Test
    void signsAndVerifiesAndRejectsTampering() {
        KeyPair pair = Ed25519Keys.generate();
        byte[] payload = "{\"licenseId\":\"abc\"}".getBytes(StandardCharsets.UTF_8);
        byte[] signature = Ed25519Keys.sign(pair.getPrivate(), payload);
        assertTrue(Ed25519Keys.verify(pair.getPublic(), payload, signature));
        assertFalse(Ed25519Keys.verify(pair.getPublic(), "other".getBytes(StandardCharsets.UTF_8), signature));
    }

    @Test
    void publicKeySpkiRoundTrips() {
        KeyPair pair = Ed25519Keys.generate();
        String encoded = Ed25519Keys.encodePublicKey(pair.getPublic());
        assertArrayEquals(
                pair.getPublic().getEncoded(), Ed25519Keys.decodePublicKey(encoded).getEncoded());
    }

    @Test
    void rejectsInvalidPublicKey() {
        assertThrows(IllegalArgumentException.class, () -> Ed25519Keys.decodePublicKey("not-base64"));
    }

    @Test
    void fingerprintIsStableSha256OfSpkiAndRejectsInvalidKey() {
        KeyPair first = Ed25519Keys.generate();
        KeyPair second = Ed25519Keys.generate();
        String firstEncoded = Ed25519Keys.encodePublicKey(first.getPublic());
        String secondEncoded = Ed25519Keys.encodePublicKey(second.getPublic());
        String fingerprint = Ed25519Keys.fingerprint(firstEncoded);
        assertTrue(fingerprint.matches("[0-9a-f]{64}"));
        assertTrue(fingerprint.equals(Ed25519Keys.fingerprint(firstEncoded)));
        assertFalse(fingerprint.equals(Ed25519Keys.fingerprint(secondEncoded)));
        assertThrows(IllegalArgumentException.class, () -> Ed25519Keys.fingerprint("not-base64"));
    }
}
