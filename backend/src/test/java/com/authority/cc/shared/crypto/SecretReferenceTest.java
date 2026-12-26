package com.authority.cc.shared.crypto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SecretReferenceTest {

    @TempDir
    Path tempDir;

    @Test
    void resolvesLiteralReference() {
        SecretReference reference = SecretReference.resolve("mfa", "  YWJjZGVmZ2hpamtsbW5vcHFyc3R1dnd4  ");
        assertEquals(SecretReference.Kind.LITERAL, reference.kind());
        assertEquals("YWJjZGVmZ2hpamtsbW5vcHFyc3R1dnd4", reference.value());
        assertFalse(reference.opaque());
        assertFalse(reference.writable());
        assertFalse(reference.fingerprint().isBlank());
        assertEquals(16, reference.fingerprint().length());
    }

    @Test
    void resolvesFileReferenceAndFingerprintsContentNotPath() throws Exception {
        Path secretFile = tempDir.resolve("mfa.key");
        Files.writeString(secretFile, "c2VjcmV0LTEyMzQ1Njc4OTAxMjM0NTY3ODkwMTIzNA==\n");
        SecretReference reference = SecretReference.resolve("mfa", "file:" + secretFile);
        assertEquals(SecretReference.Kind.FILE, reference.kind());
        assertTrue(reference.opaque());
        assertTrue(reference.writable());
        assertEquals("c2VjcmV0LTEyMzQ1Njc4OTAxMjM0NTY3ODkwMTIzNA==", reference.value());
        assertEquals(SecretReference.fingerprint(reference.value()), reference.fingerprint());
        assertNotEquals(SecretReference.fingerprint(secretFile.toString()), reference.fingerprint());

        Path renamed = tempDir.resolve("mfa-2.key");
        Files.copy(secretFile, renamed);
        assertEquals(reference.fingerprint(), SecretReference.resolve("mfa", "file:" + renamed).fingerprint());
    }

    @Test
    void rejectsMissingOrEmptyFileReference() throws Exception {
        assertThrows(
                IllegalStateException.class,
                () -> SecretReference.resolve("mfa", "file:" + tempDir.resolve("absent.key")));
        Path empty = tempDir.resolve("empty.key");
        Files.writeString(empty, "  \n");
        assertThrows(IllegalStateException.class, () -> SecretReference.resolve("mfa", "file:" + empty));
        assertThrows(IllegalStateException.class, () -> SecretReference.resolve("mfa", "file:"));
    }

    @Test
    void rejectsMissingEnvReference() {
        assertThrows(
                IllegalStateException.class,
                () -> SecretReference.resolve("mfa", "env:CC_TEST_VARIABLE_THAT_DOES_NOT_EXIST_987654"));
        assertThrows(IllegalStateException.class, () -> SecretReference.resolve("mfa", "env:"));
    }

    @Test
    void fingerprintsAreStableAndValueDependent() {
        assertEquals(SecretReference.fingerprint("abc"), SecretReference.fingerprint("abc"));
        assertNotEquals(SecretReference.fingerprint("abc"), SecretReference.fingerprint("abd"));
        assertEquals(SecretReference.fingerprint(""), SecretReference.fingerprint((String) null));
    }
}
