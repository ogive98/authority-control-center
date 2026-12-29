package com.authority.cc.billing.domain;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class MultiCurrencyRulesTest {

    @Test
    void operationCurrencyMustMatchInvoiceCurrency() {
        assertDoesNotThrow(() -> MultiCurrencyRules.requireSameCurrency("EUR", "EUR", "Payment"));
        assertThrows(IllegalArgumentException.class,
                () -> MultiCurrencyRules.requireSameCurrency("EUR", "USD", "Payment"));
        assertThrows(IllegalArgumentException.class,
                () -> MultiCurrencyRules.requireSameCurrency("EUR", null, "Credit note"));
        assertThrows(IllegalArgumentException.class,
                () -> MultiCurrencyRules.requireSameCurrency(null, "EUR", "Credit note"));
    }

    @Test
    void optionalCurrencyFilterIsNormalizedAndValidated() {
        assertNull(MultiCurrencyRules.normalizeOptionalCurrency(null));
        assertNull(MultiCurrencyRules.normalizeOptionalCurrency("  "));
        assertEquals("EUR", MultiCurrencyRules.normalizeOptionalCurrency(" eur "));
        assertThrows(IllegalArgumentException.class, () -> MultiCurrencyRules.normalizeOptionalCurrency("EURO"));
        assertThrows(IllegalArgumentException.class, () -> MultiCurrencyRules.normalizeOptionalCurrency("123"));
    }

    @Test
    void exportRangeIsInclusiveAndBounded() {
        LocalDate from = LocalDate.of(2026, 1, 1);
        assertDoesNotThrow(() -> MultiCurrencyRules.validateExportRange(from, from));
        assertDoesNotThrow(() -> MultiCurrencyRules.validateExportRange(from, from.plusDays(366)));
        assertThrows(IllegalArgumentException.class,
                () -> MultiCurrencyRules.validateExportRange(from, from.plusDays(367)));
        assertThrows(IllegalArgumentException.class,
                () -> MultiCurrencyRules.validateExportRange(from, from.minusDays(1)));
        assertThrows(IllegalArgumentException.class,
                () -> MultiCurrencyRules.validateExportRange(null, from));
        assertThrows(IllegalArgumentException.class,
                () -> MultiCurrencyRules.validateExportRange(from, null));
    }
}
