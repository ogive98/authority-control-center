package com.authority.cc.shared.crypto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RecoveryCodesTest {

    @Test
    void generatesThreeWellFormedDistinctCodes() {
        List<String> batch = RecoveryCodes.generateBatch();
        assertEquals(RecoveryCodes.BATCH_SIZE, batch.size());
        Set<String> unique = new HashSet<>();
        for (String code : batch) {
            assertTrue(code.matches("[A-HJ-NP-Z2-9]{5}-[A-HJ-NP-Z2-9]{5}"), code);
            unique.add(code);
        }
        assertEquals(batch.size(), unique.size());
    }

    @Test
    void normalizeStripsSeparatorsAndUppercases() {
        assertEquals("ABCDE23456", RecoveryCodes.normalize("abcde-23456"));
        assertEquals("ABCDE23456", RecoveryCodes.normalize(" abcde 23456 "));
        assertEquals("", RecoveryCodes.normalize(null));
    }

    @Test
    void wellFormedChecksNormalizedCode() {
        assertTrue(RecoveryCodes.isWellFormed("ABCDE23456"));
        assertFalse(RecoveryCodes.isWellFormed("ABCDE2345"));
        assertFalse(RecoveryCodes.isWellFormed("ABCDE-23456"));
        assertFalse(RecoveryCodes.isWellFormed("ABCDE12I56"));
        assertFalse(RecoveryCodes.isWellFormed("ABCDE12056"));
        assertFalse(RecoveryCodes.isWellFormed(null));
    }
}
