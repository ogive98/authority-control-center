package com.authority.cc.billing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BillingMathTest {

    @Test
    void planCodeAndCurrencyValidation() {
        assertEquals("pro-annuel", BillingMath.normalizePlanCode(" PRO-Annuel "));
        assertTrue(BillingMath.isValidPlanCode("standard"));
        assertTrue(BillingMath.isValidPlanCode("pro-annuel-2026"));
        assertFalse(BillingMath.isValidPlanCode("Pro"));
        assertFalse(BillingMath.isValidPlanCode("a"));
        assertFalse(BillingMath.isValidPlanCode("1-plan"));
        assertEquals("EUR", BillingMath.normalizeCurrency(" eur "));
        assertTrue(BillingMath.isValidCurrency("EUR"));
        assertFalse(BillingMath.isValidCurrency("EURO"));
        assertFalse(BillingMath.isValidCurrency("eur"));
        assertNull(BillingInterval.parse("weekly"));
        assertEquals(BillingInterval.MONTHLY, BillingInterval.parse(" monthly "));
        assertEquals(BillingInterval.YEARLY, BillingInterval.parse("YEARLY"));
        assertEquals(InvoiceStatus.DRAFT, InvoiceStatus.parse("draft"));
        assertNull(InvoiceStatus.parse("OPEN"));
    }

    @Test
    void subtotalAndTaxUseMinorUnitsWithHalfUpRounding() {
        assertEquals(4990, BillingMath.subtotalMinor(4990, 1));
        assertEquals(19960, BillingMath.subtotalMinor(4990, 4));
        assertEquals(200, BillingMath.taxMinor(1000, 2000));
        assertEquals(0, BillingMath.taxMinor(1000, 0));
        assertEquals(55, BillingMath.taxMinor(999, 550));
        assertEquals(2847, BillingMath.totalMinor(2699, 550));
        assertThrows(IllegalArgumentException.class, () -> BillingMath.subtotalMinor(-1, 1));
        assertThrows(IllegalArgumentException.class, () -> BillingMath.subtotalMinor(100, 0));
        assertThrows(IllegalArgumentException.class, () -> BillingMath.taxMinor(100, 3001));
    }

    @Test
    void monthlyNormalizationRoundsYearlySubscriptions() {
        assertEquals(4990, BillingMath.monthlyMinor(4990, 1, BillingInterval.MONTHLY));
        assertEquals(10000, BillingMath.monthlyMinor(5000, 2, BillingInterval.MONTHLY));
        assertEquals(1000, BillingMath.monthlyMinor(12000, 1, BillingInterval.YEARLY));
        // 100,00 EUR/an -> 8,333333... EUR/mois, arrondi HALF_UP au centime -> 8,33 EUR
        assertEquals(833, BillingMath.monthlyMinor(10000, 1, BillingInterval.YEARLY));
        assertEquals(833, BillingMath.monthlyMinor(9999, 1, BillingInterval.YEARLY));
        assertEquals(834, BillingMath.monthlyMinor(10005, 1, BillingInterval.YEARLY));
        assertEquals(12000, BillingMath.annualMinor(1000));
        assertEquals(9996, BillingMath.annualMinor(833));
    }

    @Test
    void collectionRateIsPerCurrencyAndRoundedToOneDecimal() {
        assertNull(BillingMath.collectionRatePercent(0, 0));
        assertNull(BillingMath.collectionRatePercent(100, 0));
        assertEquals(100.0, BillingMath.collectionRatePercent(5000, 5000));
        assertEquals(0.0, BillingMath.collectionRatePercent(0, 5000));
        assertEquals(33.3, BillingMath.collectionRatePercent(1000, 3000));
        assertEquals(66.7, BillingMath.collectionRatePercent(2000, 3000));
    }

    @Test
    void invoiceOverdueAndBalanceHelpers() {
        LocalDate today = LocalDate.of(2026, 12, 19);
        BillingInvoice issued = invoice(InvoiceStatus.ISSUED, today.minusDays(1), 12000);
        assertTrue(issued.overdueOn(today, 0));
        assertTrue(issued.overdueOn(today, 11999));
        assertFalse(issued.overdueOn(today, 12000));
        assertFalse(invoice(InvoiceStatus.ISSUED, today, 12000).overdueOn(today, 0));
        assertFalse(invoice(InvoiceStatus.DRAFT, today.minusDays(1), 12000).overdueOn(today, 0));
        assertFalse(invoice(InvoiceStatus.PAID, today.minusDays(1), 12000).overdueOn(today, 0));
        assertFalse(invoice(InvoiceStatus.VOID, today.minusDays(1), 12000).overdueOn(today, 0));
        assertFalse(invoice(InvoiceStatus.ISSUED, null, 12000).overdueOn(today, 0));
        assertEquals(4000, issued.balanceMinor(8000));
        assertEquals(0, issued.balanceMinor(15000));
    }

    private static BillingInvoice invoice(InvoiceStatus status, LocalDate dueDate, long total) {
        Instant now = Instant.parse("2026-12-01T10:00:00Z");
        return new BillingInvoice(
                UUID.randomUUID(),
                "INV-2026-000001",
                UUID.randomUUID(),
                UUID.randomUUID(),
                null,
                "pro",
                "Pro",
                "EUR",
                BillingInterval.MONTHLY,
                10000,
                1,
                10000,
                2000,
                2000,
                total,
                LocalDate.of(2026, 12, 1),
                LocalDate.of(2027, 1, 1),
                status,
                dueDate,
                now,
                null,
                now,
                UUID.randomUUID(),
                null,
                null);
    }
}
