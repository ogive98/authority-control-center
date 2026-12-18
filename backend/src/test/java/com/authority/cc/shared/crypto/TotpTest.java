package com.authority.cc.shared.crypto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class TotpTest {

    private static final String RFC_SECRET = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";

    @Test
    void matchesRfc6238VectorForSha1AtT59() {
        assertEquals("287082", Totp.code(RFC_SECRET, Instant.ofEpochSecond(59)));
    }

    @Test
    void base32RoundTrips() {
        byte[] data = "12345678901234567890".getBytes();
        String encoded = Totp.base32Encode(data);
        assertEquals(RFC_SECRET, encoded);
        org.junit.jupiter.api.Assertions.assertArrayEquals(data, Totp.base32Decode(encoded));
    }

    @Test
    void verifyAcceptsCurrentAndAdjacentStepsOnly() {
        Instant now = Instant.ofEpochSecond(1_700_000_000L);
        String current = Totp.code(RFC_SECRET, now);
        String previous = Totp.code(RFC_SECRET, now.minusSeconds(30));
        String next = Totp.code(RFC_SECRET, now.plusSeconds(30));
        String tooOld = Totp.code(RFC_SECRET, now.minusSeconds(90));
        String tooNew = Totp.code(RFC_SECRET, now.plusSeconds(90));
        assertTrue(Totp.verify(RFC_SECRET, current, now, 1));
        assertTrue(Totp.verify(RFC_SECRET, previous, now, 1));
        assertTrue(Totp.verify(RFC_SECRET, next, now, 1));
        assertFalse(Totp.verify(RFC_SECRET, tooOld, now, 1));
        assertFalse(Totp.verify(RFC_SECRET, tooNew, now, 1));
    }

    @Test
    void verifyRejectsMalformedCodes() {
        Instant now = Instant.ofEpochSecond(59);
        assertFalse(Totp.verify(RFC_SECRET, null, now, 1));
        assertFalse(Totp.verify(RFC_SECRET, "abcdef", now, 1));
        assertFalse(Totp.verify(RFC_SECRET, "12345", now, 1));
        assertFalse(Totp.verify(RFC_SECRET, "1234567", now, 1));
    }

    @Test
    void generatedSecretHasExpectedLengthAndUriCarriesParameters() {
        String secret = Totp.generateSecret();
        assertEquals(32, secret.length());
        String uri = Totp.otpauthUri("AUTHORITY Control Center", "ops@authority.local", secret);
        assertTrue(uri.startsWith("otpauth://totp/"));
        assertTrue(uri.contains("secret=" + secret));
        assertTrue(uri.contains("issuer=AUTHORITY%20Control%20Center"));
        assertTrue(uri.contains("digits=6"));
        assertTrue(uri.contains("period=30"));
    }

    @Test
    void base32DecodeRejectsInvalidCharacters() {
        assertThrows(IllegalArgumentException.class, () -> Totp.base32Decode("INVALID!"));
    }
}
