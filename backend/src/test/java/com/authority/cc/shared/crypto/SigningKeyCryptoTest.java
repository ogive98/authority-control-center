package com.authority.cc.shared.crypto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;

class SigningKeyCryptoTest {

    private static byte[] key(int seed) {
        byte[] bytes = new byte[32];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) (seed + i);
        }
        return bytes;
    }

    @Test
    void encryptsAndDecryptsRoundTrip() {
        SigningKeyCrypto crypto = new SigningKeyCrypto(key(1), List.of());
        String ciphertext = crypto.encrypt("clé-privée-pkcs8");
        assertTrue(ciphertext.startsWith("v1:"));
        assertFalse(ciphertext.contains("clé-privée"));
        assertEquals("clé-privée-pkcs8", crypto.decrypt(ciphertext));
    }

    @Test
    void twoEncryptionsOfSameValueDiffer() {
        SigningKeyCrypto crypto = new SigningKeyCrypto(key(1), List.of());
        assertNotEquals(crypto.encrypt("secret"), crypto.encrypt("secret"));
    }

    @Test
    void wrongMasterKeyIsRejected() {
        SigningKeyCrypto crypto = new SigningKeyCrypto(key(1), List.of());
        String ciphertext = crypto.encrypt("secret");
        SigningKeyCrypto other = new SigningKeyCrypto(key(2), List.of());
        assertThrows(IllegalArgumentException.class, () -> other.decrypt(ciphertext));
    }

    @Test
    void previousMasterKeyStillDecryptsAndFlagsReEncryption() {
        SigningKeyCrypto old = new SigningKeyCrypto(key(1), List.of());
        String ciphertext = old.encrypt("secret");
        SigningKeyCrypto rotated = new SigningKeyCrypto(key(2), List.of(key(1)));
        assertEquals("secret", rotated.decrypt(ciphertext));
        assertTrue(rotated.needsReEncrypt(ciphertext));
        String reEncrypted = rotated.encrypt("secret");
        assertFalse(rotated.needsReEncrypt(reEncrypted));
    }

    @Test
    void rejectsPlaintextEnvelope() {
        SigningKeyCrypto crypto = new SigningKeyCrypto(key(1), List.of());
        assertThrows(IllegalArgumentException.class, () -> crypto.decrypt("private-key-in-clear"));
    }

    @Test
    void masterKeyMustBeBase64Of32Bytes() {
        assertThrows(IllegalArgumentException.class, () -> SigningKeyCrypto.decodeMasterKey(""));
        assertThrows(IllegalArgumentException.class, () -> SigningKeyCrypto.decodeMasterKey("pas-du-base64!!"));
        assertThrows(
                IllegalArgumentException.class,
                () -> SigningKeyCrypto.decodeMasterKey(Base64.getEncoder().encodeToString(new byte[16])));
        assertEquals(32, SigningKeyCrypto.decodeMasterKey(Base64.getEncoder().encodeToString(key(1))).length);
    }

    @Test
    void rotatesMasterKeyInMemoryKeepingOldKeyForDecryptionOnly() {
        SigningKeyCrypto crypto = new SigningKeyCrypto(key(1), List.of());
        String legacy = crypto.encrypt("clé-privée-pkcs8");
        crypto.rotate(key(2));
        assertEquals("clé-privée-pkcs8", crypto.decrypt(legacy));
        assertTrue(crypto.needsReEncrypt(legacy));
        String reEncrypted = crypto.encrypt(crypto.decrypt(legacy));
        assertFalse(crypto.needsReEncrypt(reEncrypted));
        assertEquals("clé-privée-pkcs8", new SigningKeyCrypto(key(2), List.of()).decrypt(reEncrypted));
        assertThrows(IllegalArgumentException.class, () -> new SigningKeyCrypto(key(1), List.of()).decrypt(reEncrypted));
    }
}
