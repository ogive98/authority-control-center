package com.authority.cc.instances.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class EnrollmentTokensTest {

    @Test
    void generatedTokensMatchExpectedShapeAndAreUnique() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            String token = EnrollmentTokens.generate();
            assertTrue(EnrollmentTokens.isWellFormed(token), token);
            assertTrue(token.matches("^CCENR(-[A-Z0-9]{4}){3}$"), token);
            assertTrue(seen.add(token));
        }
    }

    @Test
    void hashIsNormalizedAndStable() {
        String token = EnrollmentTokens.generate();
        assertEquals(EnrollmentTokens.hash(token), EnrollmentTokens.hash("  " + token.toLowerCase() + " "));
        assertNotEquals(EnrollmentTokens.hash(token), EnrollmentTokens.hash(EnrollmentTokens.generate()));
    }

    @Test
    void rejectsMalformedTokens() {
        assertEquals(false, EnrollmentTokens.isWellFormed("CCENR-1234"));
        assertEquals(false, EnrollmentTokens.isWellFormed(""));
        assertEquals(false, EnrollmentTokens.isWellFormed(null));
    }
}
