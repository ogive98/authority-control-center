package com.authority.cc.slo.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class SloMathTest {

    @Test
    void aggregateMergesHistogramsAndComputesUpperBoundPercentiles() {
        SloAggregate samples = SloAggregate.empty();
        for (long ms : new long[] {10, 60, 150, 250, 400, 900, 1500, 3000, 8000, 20000}) {
            samples = samples.plus(SloAggregate.sample(ms));
        }
        assertEquals(10, samples.requests());
        assertEquals(20000, samples.maxMs());
        assertEquals(500, samples.percentile(50));
        assertEquals(20000, samples.percentile(95));
        assertEquals(20000, samples.percentile(99));
        assertEquals(20000, SloAggregate.empty().plus(SloAggregate.sample(20000)).percentile(99));
        assertNull(SloAggregate.empty().percentile(95));
        assertThrows(IllegalArgumentException.class, () -> new SloAggregate(-1, 0, null, 0));
    }

    @Test
    void availabilityAndErrorBudgetFollowTargets() {
        SloAggregate health = new SloAggregate(1000, 0, null, 0);
        assertEquals(100.0, SloMath.availabilityPercent(health));
        assertEquals(100.0, SloMath.errorBudgetRemainingPercent(100.0, 99.5));
        assertEquals(SloStatus.OK, SloMath.availabilityStatus(100.0, 99.5));

        SloAggregate withError = new SloAggregate(1000, 1, null, 0);
        double availability = SloMath.availabilityPercent(withError);
        assertEquals(99.9, Math.round(availability * 100) / 100.0, 1e-9);
        assertEquals(80.02, Math.round(SloMath.errorBudgetRemainingPercent(availability, 99.5) * 100) / 100.0, 1e-9);
        assertEquals(SloStatus.OK, SloMath.availabilityStatus(availability, 99.5));

        assertEquals(SloStatus.WARN, SloMath.availabilityStatus(99.9, 99.9 - 0.0001));
        assertEquals(SloStatus.BREACH, SloMath.availabilityStatus(99.0, 99.5));
        assertEquals(0.0, SloMath.errorBudgetRemainingPercent(99.0, 99.5));
        assertNull(SloMath.availabilityPercent(SloAggregate.empty()));
        assertEquals(SloStatus.NO_DATA, SloMath.availabilityStatus(null, 99.5));
    }

    @Test
    void latencyStatusWarnsAtEightyPercentThenBreaches() {
        assertEquals(SloStatus.NO_DATA, SloMath.latencyStatus(null, 500));
        assertEquals(SloStatus.OK, SloMath.latencyStatus(400, 500));
        assertEquals(SloStatus.WARN, SloMath.latencyStatus(401, 500));
        assertEquals(SloStatus.WARN, SloMath.latencyStatus(500, 500));
        assertEquals(SloStatus.BREACH, SloMath.latencyStatus(501, 500));
    }

    @Test
    void windowsExposeStepsAndRejectUnknownKeys() {
        assertEquals(60, SloWindow.HOUR.stepSeconds());
        assertEquals(600, SloWindow.DAY.stepSeconds());
        assertEquals(3600, SloWindow.WEEK.stepSeconds());
        assertEquals(21600, SloWindow.MONTH.stepSeconds());
        assertEquals(SloWindow.DAY, SloWindow.parse("24h"));
        assertThrows(IllegalArgumentException.class, () -> SloWindow.parse("2y"));
        assertThrows(IllegalArgumentException.class, () -> SloEndpoint.fromKey("login;drop"));
    }
}
