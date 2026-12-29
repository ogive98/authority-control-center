package com.authority.cc.billing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CreditNoteRulesTest {

    @Test
    void onlyIssuedInvoicesCanReceiveCreditNotes() {
        assertTrue(CreditNoteRules.canIssue(InvoiceStatus.ISSUED));
        assertFalse(CreditNoteRules.canIssue(InvoiceStatus.DRAFT));
        assertFalse(CreditNoteRules.canIssue(InvoiceStatus.PAID));
        assertFalse(CreditNoteRules.canIssue(InvoiceStatus.VOID));
    }

    @Test
    void remainingBalanceSubtractsPaymentsAndCredits() {
        assertEquals(12000, CreditNoteRules.remainingMinor(12000, 0, 0));
        assertEquals(7000, CreditNoteRules.remainingMinor(12000, 3000, 2000));
        assertEquals(0, CreditNoteRules.remainingMinor(12000, 12000, 0));
        assertEquals(0, CreditNoteRules.remainingMinor(12000, 15000, 0));
        assertThrows(IllegalArgumentException.class, () -> CreditNoteRules.remainingMinor(-1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> CreditNoteRules.remainingMinor(100, -1, 0));
    }

    @Test
    void computeTaxAtCentWithHalfUpAndEnforceCap() {
        CreditNoteRules.CreditAmounts partial =
                CreditNoteRules.compute(1000, 2000, 12000);
        assertEquals(1000, partial.subtotalMinor());
        assertEquals(200, partial.taxMinor());
        assertEquals(1200, partial.totalMinor());
        CreditNoteRules.CreditAmounts rounded =
                CreditNoteRules.compute(999, 550, 2000);
        assertEquals(55, rounded.taxMinor());
        assertEquals(1054, rounded.totalMinor());
        CreditNoteRules.CreditAmounts exact = CreditNoteRules.compute(12000, 0, 12000);
        assertEquals(12000, exact.totalMinor());
        assertThrows(IllegalArgumentException.class, () -> CreditNoteRules.compute(0, 2000, 12000));
        assertThrows(IllegalArgumentException.class, () -> CreditNoteRules.compute(-5, 2000, 12000));
        assertThrows(IllegalArgumentException.class, () -> CreditNoteRules.compute(10001, 2000, 12000));
        assertThrows(IllegalArgumentException.class, () -> CreditNoteRules.compute(1000, 2000, 1199));
    }

    @Test
    void numbersUseAvYearPrefixWithSixDigits() {
        assertEquals("AV-2026-000001", CreditNoteRules.formatNumber(2026, 1));
        assertEquals("AV-2026-000042", CreditNoteRules.formatNumber(2026, 42));
        assertEquals("AV-2026-", CreditNoteRules.numberPrefix(2026));
        assertThrows(IllegalArgumentException.class, () -> CreditNoteRules.formatNumber(2026, 0));
    }
}
