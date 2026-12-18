package com.authority.cc.supervision.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class SupervisionMetricsTest {

    @Test
    void failureRateIsNullWithoutCompletedCommands() {
        assertNull(SupervisionMetrics.failureRatePercent(0, 0));
        assertNull(SupervisionMetrics.failureRatePercent(-1, 0));
    }

    @Test
    void failureRateUsesCompletedCommandsAndRoundsToOneDecimal() {
        assertEquals(33.3, SupervisionMetrics.failureRatePercent(2, 1));
        assertEquals(0.0, SupervisionMetrics.failureRatePercent(4, 0));
        assertEquals(100.0, SupervisionMetrics.failureRatePercent(0, 3));
        assertEquals(50.0, SupervisionMetrics.failureRatePercent(5, 5));
        assertEquals(66.7, SupervisionMetrics.failureRatePercent(1, 2));
    }

    @Test
    void round3HandlesNullsAndValues() {
        assertNull(SupervisionMetrics.round3(null));
        assertEquals(1.235, SupervisionMetrics.round3(1.23456));
        assertEquals(2.0, SupervisionMetrics.round3(2.0));
    }

    @Test
    void severityRankOrdersCriticalWarnInfo() {
        assertEquals("0", SupervisionMetrics.severityRank("CRITICAL"));
        assertEquals("1", SupervisionMetrics.severityRank("WARN"));
        assertEquals("2", SupervisionMetrics.severityRank("INFO"));
        assertEquals("2", SupervisionMetrics.severityRank(null));
    }
}
