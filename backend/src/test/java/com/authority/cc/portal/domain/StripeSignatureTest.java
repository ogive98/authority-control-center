package com.authority.cc.portal.domain;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class StripeSignatureTest {

    private static final String SECRET = "whsec_test_secret";
    private static final byte[] PAYLOAD = "{\"id\":\"evt_1\",\"type\":\"checkout.session.completed\"}"
            .getBytes(StandardCharsets.UTF_8);
    private static final Instant NOW = Instant.ofEpochSecond(1_700_000_000L);

    @Test
    void acceptsValidSignatureWithinTolerance() {
        long t = NOW.getEpochSecond();
        String header = "t=" + t + ",v1=" + StripeSignature.sign(t, PAYLOAD, SECRET);
        assertTrue(StripeSignature.verify(PAYLOAD, header, SECRET, Duration.ofMinutes(5), NOW));
    }

    @Test
    void rejectsTamperedPayload() {
        long t = NOW.getEpochSecond();
        String header = "t=" + t + ",v1=" + StripeSignature.sign(t, PAYLOAD, SECRET);
        byte[] tampered = "{\"id\":\"evt_2\",\"type\":\"checkout.session.completed\"}"
                .getBytes(StandardCharsets.UTF_8);
        assertFalse(StripeSignature.verify(tampered, header, SECRET, Duration.ofMinutes(5), NOW));
    }

    @Test
    void rejectsExpiredTimestamp() {
        long t = NOW.getEpochSecond() - 600;
        String header = "t=" + t + ",v1=" + StripeSignature.sign(t, PAYLOAD, SECRET);
        assertFalse(StripeSignature.verify(PAYLOAD, header, SECRET, Duration.ofMinutes(5), NOW));
    }

    @Test
    void rejectsWrongSecretAndMalformedHeaders() {
        long t = NOW.getEpochSecond();
        String header = "t=" + t + ",v1=" + StripeSignature.sign(t, PAYLOAD, "other");
        assertFalse(StripeSignature.verify(PAYLOAD, header, SECRET, Duration.ofMinutes(5), NOW));
        assertFalse(StripeSignature.verify(PAYLOAD, "garbage", SECRET, Duration.ofMinutes(5), NOW));
        assertFalse(StripeSignature.verify(PAYLOAD, null, SECRET, Duration.ofMinutes(5), NOW));
        assertFalse(StripeSignature.verify(null, header, SECRET, Duration.ofMinutes(5), NOW));
        assertFalse(StripeSignature.verify(PAYLOAD, header, "", Duration.ofMinutes(5), NOW));
    }

    @Test
    void acceptsAnyMatchingV1WhenMultipleSignaturesProvided() {
        long t = NOW.getEpochSecond();
        String header = "t=" + t + ",v1=bad,v1=" + StripeSignature.sign(t, PAYLOAD, SECRET);
        assertTrue(StripeSignature.verify(PAYLOAD, header, SECRET, Duration.ofMinutes(5), NOW));
    }
}
