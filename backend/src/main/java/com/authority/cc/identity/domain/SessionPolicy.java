package com.authority.cc.identity.domain;

/** Plafond de sessions actives par opérateur (CC-ADR-021) — logique pure. */
public final class SessionPolicy {

    public static final int DEFAULT_MAX_SESSIONS = 5;

    private SessionPolicy() {}

    public static int evictionsNeeded(int activeSessions, int maxSessions) {
        if (maxSessions <= 0) {
            return 0;
        }
        return Math.max(0, activeSessions - maxSessions);
    }
}
