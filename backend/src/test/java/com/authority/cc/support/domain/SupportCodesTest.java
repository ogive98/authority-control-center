package com.authority.cc.support.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class SupportCodesTest {

    private static final Instant T0 = Instant.parse("2026-12-22T10:00:00Z");

    @Test
    void computesSlaDueDatesByPriority() {
        assertEquals(T0.plus(Duration.ofHours(1)), SupportCodes.slaDue("P1", T0).responseDueAt());
        assertEquals(T0.plus(Duration.ofHours(8)), SupportCodes.slaDue("P1", T0).resolutionDueAt());
        assertEquals(T0.plus(Duration.ofHours(4)), SupportCodes.slaDue("P2", T0).responseDueAt());
        assertEquals(T0.plus(Duration.ofHours(24)), SupportCodes.slaDue("P2", T0).resolutionDueAt());
        assertEquals(T0.plus(Duration.ofHours(8)), SupportCodes.slaDue("P3", T0).responseDueAt());
        assertEquals(T0.plus(Duration.ofHours(72)), SupportCodes.slaDue("P3", T0).resolutionDueAt());
        assertEquals(T0.plus(Duration.ofHours(24)), SupportCodes.slaDue("P4", T0).responseDueAt());
        assertEquals(T0.plus(Duration.ofHours(120)), SupportCodes.slaDue("P4", T0).resolutionDueAt());
    }

    @Test
    void derivesSlaStates() {
        Instant due = T0.plus(Duration.ofHours(4));
        assertEquals("PENDING", SupportCodes.responseState(null, due, T0.plus(Duration.ofHours(1))));
        assertEquals("OVERDUE", SupportCodes.responseState(null, due, due.plusSeconds(1)));
        assertEquals("MET", SupportCodes.responseState(due, due, T0));
        assertEquals("BREACHED", SupportCodes.responseState(due.plusSeconds(1), due, T0));
        assertEquals("PENDING", SupportCodes.resolutionState(null, due, T0.plus(Duration.ofHours(1))));
        assertEquals("OVERDUE", SupportCodes.resolutionState(null, due, due.plusSeconds(1)));
        assertEquals("MET", SupportCodes.resolutionState(due.minusSeconds(1), due, T0));
        assertEquals("BREACHED", SupportCodes.resolutionState(due.plusSeconds(1), due, T0));
    }

    @Test
    void derivesOverallSlaState() {
        assertEquals("ON_TRACK", SupportCodes.overallSlaState("OPEN", "PENDING", "PENDING"));
        assertEquals("OVERDUE", SupportCodes.overallSlaState("OPEN", "PENDING", "OVERDUE"));
        assertEquals("BREACHED", SupportCodes.overallSlaState("RESOLVED", "MET", "BREACHED"));
        assertEquals("MET", SupportCodes.overallSlaState("RESOLVED", "MET", "MET"));
        assertEquals("CLOSED", SupportCodes.overallSlaState("CLOSED", "MET", "MET"));
        assertEquals("BREACHED", SupportCodes.overallSlaState("CLOSED", "MET", "BREACHED"));
    }

    @Test
    void enforcesStatusTransitions() {
        assertTrue(SupportCodes.canTransition("OPEN", "IN_PROGRESS"));
        assertTrue(SupportCodes.canTransition("OPEN", "WAITING_CUSTOMER"));
        assertTrue(SupportCodes.canTransition("OPEN", "RESOLVED"));
        assertFalse(SupportCodes.canTransition("OPEN", "CLOSED"));
        assertTrue(SupportCodes.canTransition("IN_PROGRESS", "WAITING_CUSTOMER"));
        assertTrue(SupportCodes.canTransition("WAITING_CUSTOMER", "IN_PROGRESS"));
        assertTrue(SupportCodes.canTransition("RESOLVED", "CLOSED"));
        assertTrue(SupportCodes.canTransition("RESOLVED", "IN_PROGRESS"));
        assertFalse(SupportCodes.canTransition("RESOLVED", "OPEN"));
        assertFalse(SupportCodes.canTransition("CLOSED", "IN_PROGRESS"));
        assertFalse(SupportCodes.canTransition("OPEN", "OPEN"));
    }

    @Test
    void validatesNumbersSlugsScoresAndConsentWindow() {
        assertEquals("SUP-2026-000042", SupportCodes.formatTicketNumber(2026, 42));
        assertTrue(SupportCodes.isValidTicketNumber("SUP-2026-000042"));
        assertFalse(SupportCodes.isValidTicketNumber("SUP-26-42"));
        assertTrue(SupportCodes.isValidSlug("sla-response-guide"));
        assertFalse(SupportCodes.isValidSlug("Upper-Slug"));
        assertFalse(SupportCodes.isValidSlug("x"));
        assertTrue(SupportCodes.isValidScore(1));
        assertTrue(SupportCodes.isValidScore(5));
        assertFalse(SupportCodes.isValidScore(0));
        assertFalse(SupportCodes.isValidScore(6));
        assertTrue(SupportCodes.isValidConsentWindow(T0, T0.plus(Duration.ofDays(7))));
        assertFalse(SupportCodes.isValidConsentWindow(T0, T0.plus(Duration.ofDays(7)).plusSeconds(1)));
        assertFalse(SupportCodes.isValidConsentWindow(T0, T0));
    }
}
