package com.authority.cc.identity.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class SessionPolicyTest {

    @Test
    void evictsOldestOnlyBeyondCap() {
        assertEquals(0, SessionPolicy.evictionsNeeded(1, 5));
        assertEquals(0, SessionPolicy.evictionsNeeded(5, 5));
        assertEquals(1, SessionPolicy.evictionsNeeded(6, 5));
        assertEquals(3, SessionPolicy.evictionsNeeded(8, 5));
        assertEquals(0, SessionPolicy.evictionsNeeded(9, 0));
        assertEquals(0, SessionPolicy.evictionsNeeded(0, 5));
    }
}
