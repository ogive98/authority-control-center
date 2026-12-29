package com.authority.cc.billing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class DunningRulesTest {

    @Test
    void parseDaysRequiresThreeIncreasingPositiveThresholds() {
        assertEquals(List.of(7, 14, 30), DunningRules.parseDays(null));
        assertEquals(List.of(7, 14, 30), DunningRules.parseDays(" "));
        assertEquals(List.of(5, 10, 15), DunningRules.parseDays(" 5, 10 ,15 "));
        assertThrows(IllegalArgumentException.class, () -> DunningRules.parseDays("5,10"));
        assertThrows(IllegalArgumentException.class, () -> DunningRules.parseDays("5,10,15,20"));
        assertThrows(IllegalArgumentException.class, () -> DunningRules.parseDays("5,5,15"));
        assertThrows(IllegalArgumentException.class, () -> DunningRules.parseDays("10,5,15"));
        assertThrows(IllegalArgumentException.class, () -> DunningRules.parseDays("0,5,10"));
        assertThrows(IllegalArgumentException.class, () -> DunningRules.parseDays("a,b,c"));
    }

    @Test
    void overdueEligibilityStopsPaidVoidDraftAndSettledInvoices() {
        LocalDate today = LocalDate.of(2026, 12, 29);
        LocalDate yesterday = today.minusDays(1);
        assertTrue(DunningRules.eligible(InvoiceStatus.ISSUED, yesterday, 100, today));
        assertFalse(DunningRules.eligible(InvoiceStatus.DRAFT, yesterday, 100, today));
        assertFalse(DunningRules.eligible(InvoiceStatus.PAID, yesterday, 100, today));
        assertFalse(DunningRules.eligible(InvoiceStatus.VOID, yesterday, 100, today));
        assertFalse(DunningRules.eligible(InvoiceStatus.ISSUED, yesterday, 0, today));
        assertFalse(DunningRules.eligible(InvoiceStatus.ISSUED, today, 100, today));
        assertFalse(DunningRules.eligible(InvoiceStatus.ISSUED, null, 100, today));
        assertEquals(5, DunningRules.daysOverdue(today, today.minusDays(5)));
        assertEquals(0, DunningRules.daysOverdue(today, today.plusDays(2)));
        assertEquals(0, DunningRules.daysOverdue(today, null));
    }

    @Test
    void levelsFollowThresholdsAndManualLevelsAreSequential() {
        List<Integer> thresholds = List.of(7, 14, 30);
        assertEquals(0, DunningRules.dueLevel(6, thresholds));
        assertEquals(1, DunningRules.dueLevel(7, thresholds));
        assertEquals(1, DunningRules.dueLevel(13, thresholds));
        assertEquals(2, DunningRules.dueLevel(14, thresholds));
        assertEquals(3, DunningRules.dueLevel(30, thresholds));
        assertEquals(3, DunningRules.dueLevel(400, thresholds));
        assertEquals(List.of(), DunningRules.dueLevels(3, thresholds));
        assertEquals(List.of(1), DunningRules.dueLevels(7, thresholds));
        assertEquals(List.of(1, 2, 3), DunningRules.dueLevels(45, thresholds));
        assertEquals(1, DunningRules.nextManualLevel(0));
        assertEquals(2, DunningRules.nextManualLevel(1));
        assertEquals(3, DunningRules.nextManualLevel(2));
        assertEquals(0, DunningRules.nextManualLevel(3));
        assertThrows(IllegalArgumentException.class, () -> DunningRules.nextManualLevel(-1));
    }
}
