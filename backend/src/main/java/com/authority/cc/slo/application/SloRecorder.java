package com.authority.cc.slo.application;

import com.authority.cc.slo.domain.SloAggregate;
import com.authority.cc.slo.domain.SloEndpoint;
import com.authority.cc.slo.domain.SloMinuteSample;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/** Accumule les observations SLI par minute en mémoire ; vidées vers cc_slo_minute par SloService.flush(). */
@Component
public class SloRecorder {

    private final ConcurrentHashMap<Instant, ConcurrentHashMap<SloEndpoint, MutableBucket>> buckets =
            new ConcurrentHashMap<>();

    public void record(SloEndpoint endpoint, int status, long durationNanos) {
        boolean success = status >= 200 && status < 300;
        boolean error = status >= 500 || status == 429;
        if (!success && !error) {
            return;
        }
        long durationMs = Math.max(0, durationNanos / 1_000_000L);
        int boundedMs = durationMs > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) durationMs;
        Instant minute = Instant.now().truncatedTo(ChronoUnit.MINUTES);
        buckets.compute(minute, (key, byEndpoint) -> {
            ConcurrentHashMap<SloEndpoint, MutableBucket> target =
                    byEndpoint == null ? new ConcurrentHashMap<>() : byEndpoint;
            MutableBucket bucket = target.computeIfAbsent(endpoint, ignored -> new MutableBucket());
            if (success) {
                bucket.addSuccess(boundedMs);
            } else {
                bucket.addError();
            }
            return target;
        });
    }

    public List<SloMinuteSample> drainBefore(Instant minuteExclusive) {
        List<SloMinuteSample> drained = new ArrayList<>();
        List<Instant> keys = buckets.keySet().stream()
                .filter(key -> key.isBefore(minuteExclusive))
                .sorted()
                .toList();
        for (Instant key : keys) {
            buckets.computeIfPresent(key, (minute, byEndpoint) -> {
                byEndpoint.forEach((endpoint, bucket) -> {
                    SloAggregate aggregate = bucket.toAggregate();
                    if (aggregate.requests() + aggregate.errors() > 0) {
                        drained.add(new SloMinuteSample(minute, endpoint, aggregate));
                    }
                });
                return null;
            });
        }
        return drained;
    }

    public List<SloMinuteSample> drainAll() {
        List<SloMinuteSample> drained = new ArrayList<>();
        List<Instant> keys = buckets.keySet().stream().sorted().toList();
        for (Instant key : keys) {
            buckets.computeIfPresent(key, (minute, byEndpoint) -> {
                byEndpoint.forEach((endpoint, bucket) -> {
                    SloAggregate aggregate = bucket.toAggregate();
                    if (aggregate.requests() + aggregate.errors() > 0) {
                        drained.add(new SloMinuteSample(minute, endpoint, aggregate));
                    }
                });
                return null;
            });
        }
        return drained;
    }

    public void restore(List<SloMinuteSample> samples) {
        for (SloMinuteSample sample : samples) {
            buckets.compute(sample.bucketStart(), (key, byEndpoint) -> {
                ConcurrentHashMap<SloEndpoint, MutableBucket> target =
                        byEndpoint == null ? new ConcurrentHashMap<>() : byEndpoint;
                MutableBucket bucket = target.computeIfAbsent(sample.endpoint(), ignored -> new MutableBucket());
                bucket.addAggregate(sample.aggregate());
                return target;
            });
        }
    }

    public Map<Instant, Map<SloEndpoint, SloAggregate>> snapshot() {
        Map<Instant, Map<SloEndpoint, SloAggregate>> snapshot = new LinkedHashMap<>();
        buckets.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> {
                    Map<SloEndpoint, SloAggregate> byEndpoint = new EnumMap<>(SloEndpoint.class);
                    entry.getValue().forEach((endpoint, bucket) -> {
                        SloAggregate aggregate = bucket.toAggregate();
                        if (aggregate.requests() + aggregate.errors() > 0) {
                            byEndpoint.put(endpoint, aggregate);
                        }
                    });
                    if (!byEndpoint.isEmpty()) {
                        snapshot.put(entry.getKey(), byEndpoint);
                    }
                });
        return snapshot;
    }

    public Instant latestBucket(SloEndpoint endpoint) {
        return buckets.entrySet().stream()
                .filter(entry -> entry.getValue().containsKey(endpoint))
                .map(Map.Entry::getKey)
                .max(Comparator.naturalOrder())
                .orElse(null);
    }

    private static final class MutableBucket {
        private final AtomicLong requests = new AtomicLong();
        private final AtomicLong errors = new AtomicLong();
        private final AtomicIntegerArray histogram = new AtomicIntegerArray(SloAggregate.BUCKET_COUNT);
        private final AtomicInteger maxMs = new AtomicInteger();

        synchronized void addSuccess(int durationMs) {
            requests.incrementAndGet();
            histogram.incrementAndGet(SloAggregate.bucketIndex(durationMs));
            maxMs.accumulateAndGet(durationMs, Math::max);
        }

        synchronized void addError() {
            errors.incrementAndGet();
        }

        synchronized void addAggregate(SloAggregate aggregate) {
            requests.addAndGet(aggregate.requests());
            errors.addAndGet(aggregate.errors());
            for (int i = 0; i < SloAggregate.BUCKET_COUNT; i++) {
                histogram.addAndGet(i, (int) Math.min(Integer.MAX_VALUE, aggregate.buckets()[i]));
            }
            maxMs.accumulateAndGet(aggregate.maxMs(), Math::max);
        }

        synchronized SloAggregate toAggregate() {
            long[] counts = new long[SloAggregate.BUCKET_COUNT];
            for (int i = 0; i < SloAggregate.BUCKET_COUNT; i++) {
                counts[i] = histogram.get(i);
            }
            return new SloAggregate(requests.get(), errors.get(), counts, maxMs.get());
        }
    }
}
