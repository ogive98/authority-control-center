package com.authority.cc.identity.domain;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/** Fenêtre glissante par adresse IP pour les endpoints d'authentification non authentifiés. */
public final class IpRequestThrottle {

    private static final int MAX_TRACKED_ADDRESSES = 10_000;

    private final int limit;
    private final java.time.Duration window;
    private final Clock clock;
    private final Map<String, Deque<Instant>> attempts = new HashMap<>();

    public IpRequestThrottle(int limit, java.time.Duration window, Clock clock) {
        if (limit < 1) {
            throw new IllegalArgumentException("Throttle limit must be positive");
        }
        this.limit = limit;
        this.window = window;
        this.clock = clock;
    }

    /** true quand la requête est acceptée ; bloque une adresse dès que la fenêtre contient « limit » requêtes. */
    public synchronized boolean tryAcquire(String address) {
        Instant now = clock.instant();
        prune(now);
        Deque<Instant> bucket = attempts.computeIfAbsent(address, key -> new ArrayDeque<>());
        while (!bucket.isEmpty() && !bucket.peekFirst().isAfter(now.minus(window))) {
            bucket.removeFirst();
        }
        if (bucket.size() >= limit) {
            return false;
        }
        bucket.addLast(now);
        return true;
    }

    private void prune(Instant now) {
        if (attempts.size() < MAX_TRACKED_ADDRESSES) {
            return;
        }
        Instant oldest = now.minus(window);
        attempts.values().removeIf(bucket -> bucket.isEmpty() || bucket.getLast().isBefore(oldest));
    }
}
