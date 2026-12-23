package com.authority.cc.slo.domain;

import java.util.Arrays;

public record SloAggregate(long requests, long errors, long[] buckets, int maxMs) {

    public static final long[] LATENCY_BOUNDS_MS = {50, 100, 200, 300, 500, 1000, 2000, 5000, 10000};
    public static final int BUCKET_COUNT = LATENCY_BOUNDS_MS.length + 1;

    public SloAggregate {
        buckets = buckets == null ? new long[BUCKET_COUNT] : Arrays.copyOf(buckets, BUCKET_COUNT);
        if (requests < 0 || errors < 0 || maxMs < 0) {
            throw new IllegalArgumentException("SLO aggregate values must be non-negative");
        }
        for (long count : buckets) {
            if (count < 0) {
                throw new IllegalArgumentException("SLO histogram counts must be non-negative");
            }
        }
    }

    public static SloAggregate empty() {
        return new SloAggregate(0, 0, new long[BUCKET_COUNT], 0);
    }

    public static SloAggregate sample(long durationMs) {
        long[] buckets = new long[BUCKET_COUNT];
        buckets[bucketIndex(durationMs)] = 1;
        int bounded = durationMs > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) Math.max(0, durationMs);
        return new SloAggregate(1, 0, buckets, bounded);
    }

    public static int bucketIndex(long durationMs) {
        for (int i = 0; i < LATENCY_BOUNDS_MS.length; i++) {
            if (durationMs <= LATENCY_BOUNDS_MS[i]) {
                return i;
            }
        }
        return LATENCY_BOUNDS_MS.length;
    }

    public SloAggregate plus(SloAggregate other) {
        if (other == null) {
            return this;
        }
        long[] merged = new long[BUCKET_COUNT];
        for (int i = 0; i < BUCKET_COUNT; i++) {
            merged[i] = buckets[i] + other.buckets[i];
        }
        return new SloAggregate(
                requests + other.requests,
                errors + other.errors,
                merged,
                Math.max(maxMs, other.maxMs));
    }

    public long observations() {
        long total = 0;
        for (long count : buckets) {
            total += count;
        }
        return total;
    }

    public Integer percentile(int p) {
        long total = observations();
        if (total == 0) {
            return null;
        }
        long rank = (long) Math.ceil((p / 100.0) * total);
        rank = Math.max(1, Math.min(total, rank));
        long cumulative = 0;
        for (int i = 0; i < BUCKET_COUNT; i++) {
            cumulative += buckets[i];
            if (cumulative >= rank) {
                if (i < LATENCY_BOUNDS_MS.length) {
                    return (int) LATENCY_BOUNDS_MS[i];
                }
                return maxMs > 0 ? maxMs : 10000;
            }
        }
        return maxMs > 0 ? maxMs : 10000;
    }
}
