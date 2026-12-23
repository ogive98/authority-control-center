package com.authority.cc.slo.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.authority.cc.slo.domain.SloEndpoint;
import com.authority.cc.slo.domain.SloMinuteSample;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SloRecorderTest {

    @Test
    void recordsSuccessErrorsIgnoresClientErrorsAndDrainsPastMinutes() {
        SloRecorder recorder = new SloRecorder();
        recorder.record(SloEndpoint.HEALTH, 200, 30_000_000L);
        recorder.record(SloEndpoint.HEALTH, 200, 120_000_000L);
        recorder.record(SloEndpoint.HEALTH, 503, 5_000_000L);
        recorder.record(SloEndpoint.HEALTH, 429, 5_000_000L);
        recorder.record(SloEndpoint.HEALTH, 404, 5_000_000L);
        recorder.record(SloEndpoint.LOGIN, 200, 400_000_000L);
        recorder.record(SloEndpoint.LOGIN, 401, 10_000_000L);

        Map<Instant, Map<SloEndpoint, com.authority.cc.slo.domain.SloAggregate>> snapshot = recorder.snapshot();
        assertFalse(snapshot.isEmpty());
        Map<SloEndpoint, com.authority.cc.slo.domain.SloAggregate> byEndpoint =
                snapshot.values().iterator().next();
        assertEquals(2, byEndpoint.get(SloEndpoint.HEALTH).requests());
        assertEquals(2, byEndpoint.get(SloEndpoint.HEALTH).errors());
        assertEquals(120, byEndpoint.get(SloEndpoint.HEALTH).maxMs());
        assertEquals(1, byEndpoint.get(SloEndpoint.LOGIN).requests());
        assertEquals(0, byEndpoint.get(SloEndpoint.LOGIN).errors());
        assertEquals(400, byEndpoint.get(SloEndpoint.LOGIN).maxMs());

        List<SloMinuteSample> drained = recorder.drainBefore(Instant.now().plus(1, ChronoUnit.MINUTES));
        assertEquals(2, drained.size());
        assertTrue(recorder.snapshot().isEmpty());

        recorder.restore(drained);
        assertEquals(1, recorder.snapshot().size());
        assertTrue(recorder.latestBucket(SloEndpoint.LOGIN) != null);
    }
}
