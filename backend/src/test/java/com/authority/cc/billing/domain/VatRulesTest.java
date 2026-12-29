package com.authority.cc.billing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class VatRulesTest {

    @Test
    void cgvVersionIsTrimmedAndMustMatchPattern() {
        assertEquals("2026.1", VatRules.requireCgvVersion(" 2026.1 "));
        assertEquals("v2_rc1", VatRules.requireCgvVersion("v2_rc1"));
        assertTrue(VatRules.isValidCgvVersion("2026.1"));
        assertFalse(VatRules.isValidCgvVersion(""));
        assertFalse(VatRules.isValidCgvVersion(" "));
        assertFalse(VatRules.isValidCgvVersion("-2026"));
        assertFalse(VatRules.isValidCgvVersion("2026 1"));
        assertFalse(VatRules.isValidCgvVersion("a".repeat(21)));
        assertThrows(IllegalArgumentException.class, () -> VatRules.requireCgvVersion(null));
        assertThrows(IllegalArgumentException.class, () -> VatRules.requireCgvVersion("   "));
        assertThrows(IllegalArgumentException.class, () -> VatRules.requireCgvVersion("../2026"));
    }

    @Test
    void taxRateLabelAndVatMentionUseExactMinorAmounts() {
        assertEquals("0 %", VatRules.taxRatePercentLabel(0));
        assertEquals("5.5 %", VatRules.taxRatePercentLabel(550));
        assertEquals("20 %", VatRules.taxRatePercentLabel(2000));
        assertEquals("TVA 20 % : 2.00 EUR", VatRules.vatMention(2000, 200, "EUR"));
        assertEquals("TVA 5.5 % : 0.55 EUR", VatRules.vatMention(550, 55, "EUR"));
        assertEquals("TVA 0 % : 0.00 USD", VatRules.vatMention(0, 0, "USD"));
        assertThrows(IllegalArgumentException.class, () -> VatRules.taxRatePercentLabel(3001));
        assertThrows(IllegalArgumentException.class, () -> VatRules.vatMention(2000, -1, "EUR"));
        assertThrows(IllegalArgumentException.class, () -> VatRules.vatMention(2000, 10, "EUROS"));
    }
}
