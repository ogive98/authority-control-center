package com.authority.cc.portal.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class PortalRulesTest {

    @Test
    void normalizesAndValidatesEmails() {
        assertEquals("client@example.com", PortalRules.normalizeEmail("  Client@Example.COM "));
        assertTrue(PortalRules.isValidEmail("client@example.com"));
        assertFalse(PortalRules.isValidEmail("not-an-email"));
        assertFalse(PortalRules.isValidEmail(""));
    }

    @Test
    void passwordLengthBounds() {
        assertTrue(PortalRules.isValidPassword("123456789012"));
        assertTrue(PortalRules.isValidPassword("x".repeat(200)));
        assertFalse(PortalRules.isValidPassword("short"));
        assertFalse(PortalRules.isValidPassword("x".repeat(201)));
        assertFalse(PortalRules.isValidPassword(null));
    }

    @Test
    void requireTextTrimsAndChecksBounds() {
        assertEquals("Acme", PortalRules.requireText(" Acme ", 120, "Company"));
        assertThrows(IllegalArgumentException.class, () -> PortalRules.requireText("A", 120, "Company"));
        assertThrows(IllegalArgumentException.class, () -> PortalRules.requireText("x".repeat(121), 120, "Company"));
    }

    @Test
    void normalizesCheckoutStatus() {
        assertNull(PortalRules.normalizeCheckoutStatus(" "));
        assertEquals("PENDING", PortalRules.normalizeCheckoutStatus(" pending "));
        assertThrows(IllegalArgumentException.class, () -> PortalRules.normalizeCheckoutStatus("UNKNOWN"));
    }

    @Test
    void computesPeriodEnd() {
        LocalDate start = LocalDate.of(2026, 1, 31);
        assertEquals(LocalDate.of(2026, 2, 28), PortalRules.periodEnd(start, "MONTHLY"));
        assertEquals(LocalDate.of(2027, 1, 31), PortalRules.periodEnd(start, "YEARLY"));
        assertThrows(IllegalArgumentException.class, () -> PortalRules.periodEnd(start, "WEEKLY"));
    }
}
