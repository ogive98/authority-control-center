package com.authority.cc.shared.crypto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class MfaCryptoTest {

    private static final byte[] KEY = new byte[32];

    static {
        Arrays.fill(KEY, (byte) 7);
    }

    @Test
    void encryptsAndDecryptsRoundTrip() {
        MfaCrypto crypto = new MfaCrypto(KEY);
        String secret = "JBSWY3DPEHPK3PXP";
        String encrypted = crypto.encrypt(secret);
        assertTrue(encrypted.startsWith("v1:"));
        assertNotEquals(secret, encrypted);
        assertEquals(secret, crypto.decrypt(encrypted));
    }

    @Test
    void usesRandomIvPerEncryption() {
        MfaCrypto crypto = new MfaCrypto(KEY);
        assertNotEquals(crypto.encrypt("same"), crypto.encrypt("same"));
    }

    @Test
    void tamperedCiphertextIsRejected() {
        MfaCrypto crypto = new MfaCrypto(KEY);
        String encrypted = crypto.encrypt("secret");
        byte[] raw = Base64.getDecoder().decode(encrypted.substring(3));
        raw[raw.length - 1] ^= 0x01;
        String tampered = "v1:" + Base64.getEncoder().encodeToString(raw);
        assertThrows(IllegalArgumentException.class, () -> crypto.decrypt(tampered));
    }

    @Test
    void wrongKeyIsRejected() {
        MfaCrypto crypto = new MfaCrypto(KEY);
        byte[] otherKey = new byte[32];
        otherKey[0] = 1;
        MfaCrypto other = new MfaCrypto(otherKey);
        String encrypted = crypto.encrypt("secret");
        assertThrows(IllegalArgumentException.class, () -> other.decrypt(encrypted));
    }

    @Test
    void rejectsInvalidKeysAndEnvelopes() {
        assertThrows(IllegalArgumentException.class, () -> new MfaCrypto(new byte[16]));
        assertThrows(IllegalArgumentException.class, () -> new MfaCrypto(null));
        assertThrows(IllegalArgumentException.class, () -> MfaCrypto.fromBase64(""));
        MfaCrypto crypto = new MfaCrypto(KEY);
        assertThrows(IllegalArgumentException.class, () -> crypto.decrypt("v2:abc"));
        assertThrows(IllegalArgumentException.class, () -> crypto.decrypt(null));
    }

    @Test
    void acceptsBase64Key() {
        String encoded = Base64.getEncoder().encodeToString(KEY);
        MfaCrypto crypto = MfaCrypto.fromBase64(encoded);
        assertEquals("ok", crypto.decrypt(crypto.encrypt("ok")));
    }

    @Test
    void decryptsWithPreviousKeyAndReportsReEncryptionNeed() {
        byte[] previousKey = new byte[32];
        Arrays.fill(previousKey, (byte) 9);
        MfaCrypto previous = new MfaCrypto(previousKey);
        String legacy = previous.encrypt("JBSWY3DPEHPK3PXP");

        MfaCrypto rotated = new MfaCrypto(KEY, java.util.List.of(previousKey));
        assertEquals("JBSWY3DPEHPK3PXP", rotated.decrypt(legacy));
        assertTrue(rotated.needsReEncrypt(legacy));
        String reEncrypted = rotated.encrypt(rotated.decrypt(legacy));
        assertEquals("JBSWY3DPEHPK3PXP", rotated.decrypt(reEncrypted));
        assertTrue(!rotated.needsReEncrypt(reEncrypted));
        assertTrue(!rotated.needsReEncrypt(null));
        assertThrows(IllegalArgumentException.class, () -> new MfaCrypto(KEY).decrypt(legacy));
    }

    @Test
    void rotatesKeyInMemoryKeepingOldKeyForDecryptionOnly() {
        byte[] newKey = new byte[32];
        Arrays.fill(newKey, (byte) 11);
        MfaCrypto crypto = new MfaCrypto(KEY);
        String legacy = crypto.encrypt("JBSWY3DPEHPK3PXP");
        crypto.rotate(newKey);
        assertEquals("JBSWY3DPEHPK3PXP", crypto.decrypt(legacy));
        assertTrue(crypto.needsReEncrypt(legacy));
        String reEncrypted = crypto.encrypt(crypto.decrypt(legacy));
        assertTrue(!crypto.needsReEncrypt(reEncrypted));
        assertEquals("JBSWY3DPEHPK3PXP", new MfaCrypto(newKey).decrypt(reEncrypted));
        assertThrows(IllegalArgumentException.class, () -> new MfaCrypto(KEY).decrypt(reEncrypted));
    }
}
