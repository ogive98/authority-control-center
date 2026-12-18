package com.authority.cc.editions.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class EditionCodesTest {

    @Test
    void normalizesAndValidatesEditionCodes() {
        assertEquals("hybrid", EditionCodes.normalize("  Hybrid "));
        assertEquals("", EditionCodes.normalize(null));
        assertTrue(EditionCodes.isValid("standard"));
        assertTrue(EditionCodes.isValid("pro-2026"));
        assertFalse(EditionCodes.isValid("A"));
        assertFalse(EditionCodes.isValid("Pro"));
        assertFalse(EditionCodes.isValid("bad code"));
        assertFalse(EditionCodes.isValid("1pro"));
    }
}
