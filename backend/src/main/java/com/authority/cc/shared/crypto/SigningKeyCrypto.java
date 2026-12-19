package com.authority.cc.shared.crypto;

import java.nio.charset.StandardCharsets;
import java.security.spec.AlgorithmParameterSpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Enveloppe AES-256-GCM d'une clé privée de signature, sous une clé maîtresse portée par l'environnement. */
public final class SigningKeyCrypto {

    private static final String PREFIX = "v1:";
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec current;
    private final List<SecretKeySpec> previous;

    public SigningKeyCrypto(byte[] currentKey, List<byte[]> previousKeys) {
        this.current = aesKey(currentKey);
        this.previous = previousKeys.stream().map(SigningKeyCrypto::aesKey).toList();
    }

    public static byte[] decodeMasterKey(String base64Key) {
        if (base64Key == null || base64Key.isBlank()) {
            throw new IllegalArgumentException("Signing master key is missing");
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(base64Key.trim());
            if (decoded.length != 32) {
                throw new IllegalArgumentException("Signing master key must be 32 bytes");
            }
            return decoded;
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Signing master key must be base64, 32 bytes");
        }
    }

    public String encrypt(String plaintext) {
        try {
            byte[] iv = Hashing.randomBytes(IV_LENGTH);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, current, (AlgorithmParameterSpec) new GCMParameterSpec(TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[IV_LENGTH + ciphertext.length];
            System.arraycopy(iv, 0, combined, 0, IV_LENGTH);
            System.arraycopy(ciphertext, 0, combined, IV_LENGTH, ciphertext.length);
            return PREFIX + Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            throw new IllegalStateException("Signing key encryption failed", e);
        }
    }

    /** Déchiffre avec la clé maîtresse courante, puis avec la précédente (rotation de la clé maîtresse). */
    public String decrypt(String value) {
        if (value == null || !value.startsWith(PREFIX)) {
            throw new IllegalArgumentException("Unsupported signing key ciphertext envelope");
        }
        for (SecretKeySpec key : concat(current, previous)) {
            String plaintext = tryDecrypt(value, key);
            if (plaintext != null) {
                return plaintext;
            }
        }
        throw new IllegalArgumentException("Signing key decryption failed");
    }

    public boolean needsReEncrypt(String value) {
        return value != null && value.startsWith(PREFIX) && tryDecrypt(value, current) == null;
    }

    private static String tryDecrypt(String value, SecretKeySpec key) {
        try {
            byte[] combined = Base64.getDecoder().decode(value.substring(PREFIX.length()));
            if (combined.length <= IV_LENGTH) {
                return null;
            }
            byte[] iv = Arrays.copyOfRange(combined, 0, IV_LENGTH);
            byte[] ciphertext = Arrays.copyOfRange(combined, IV_LENGTH, combined.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, (AlgorithmParameterSpec) new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    private static SecretKeySpec aesKey(byte[] keyBytes) {
        if (keyBytes == null || keyBytes.length != 32) {
            throw new IllegalArgumentException("Signing master key must be 32 bytes");
        }
        return new SecretKeySpec(keyBytes, "AES");
    }

    private static List<SecretKeySpec> concat(SecretKeySpec head, List<SecretKeySpec> tail) {
        SecretKeySpec[] all = new SecretKeySpec[tail.size() + 1];
        all[0] = head;
        for (int i = 0; i < tail.size(); i++) {
            all[i + 1] = tail.get(i);
        }
        return List.of(all);
    }
}
