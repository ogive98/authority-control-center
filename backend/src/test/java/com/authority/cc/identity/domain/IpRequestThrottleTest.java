package com.authority.cc.identity.domain;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class IpRequestThrottleTest {

    private static final Instant START = Instant.parse("2026-12-19T10:00:00Z");

    @Test
    void allowsUpToLimitPerWindowAndBlocksBeyond() {
        MutableClock clock = new MutableClock();
        IpRequestThrottle throttle = new IpRequestThrottle(3, Duration.ofSeconds(60), clock);
        assertTrue(throttle.tryAcquire("203.0.113.10"));
        assertTrue(throttle.tryAcquire("203.0.113.10"));
        assertTrue(throttle.tryAcquire("203.0.113.10"));
        assertFalse(throttle.tryAcquire("203.0.113.10"));
        assertTrue(throttle.tryAcquire("203.0.113.11"), "une autre adresse n'est pas affectée");
    }

    @Test
    void releasesTheWindowOnceOldestAttemptExpires() {
        MutableClock clock = new MutableClock();
        IpRequestThrottle throttle = new IpRequestThrottle(2, Duration.ofSeconds(60), clock);
        assertTrue(throttle.tryAcquire("203.0.113.10"));
        clock.advance(Duration.ofSeconds(40));
        assertTrue(throttle.tryAcquire("203.0.113.10"));
        assertFalse(throttle.tryAcquire("203.0.113.10"));
        clock.advance(Duration.ofSeconds(21));
        assertTrue(throttle.tryAcquire("203.0.113.10"), "la première tentative est sortie de la fenêtre");
    }

    @Test
    void rejectsNonPositiveLimit() {
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> new IpRequestThrottle(0, Duration.ofSeconds(60), Clock.systemUTC()));
    }

    private static final class MutableClock extends Clock {
        private Instant now = START;

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }
    }
}
