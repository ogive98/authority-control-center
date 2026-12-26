package com.authority.cc.agent.domain;

import java.time.Duration;
import java.time.Instant;

/** Règles pures du diagnostic de démarrage runtime d'une installation (L18, CC-ADR-028). */
public final class BootstrapDiagnostics {

    public enum State {
        NEVER_PULLED,
        HEALTHY,
        STALE,
        REFUSED,
        REVOKED
    }

    private BootstrapDiagnostics() {}

    /**
     * État dérivé du statut d'installation et des derniers événements d'audit de bootstrap.
     * Une installation révoquée prime sur tout historique ; un refus plus récent qu'un pull l'emporte ;
     * un pull plus vieux que la fenêtre de fraîcheur donne STALE.
     */
    public static State state(
            String installationStatus,
            Long lastPullSequence,
            Instant lastPullAt,
            Long lastRefusalSequence,
            Instant lastRefusalAt,
            Instant now,
            Duration staleAfter) {
        if ("REVOKED".equals(installationStatus)) {
            return State.REVOKED;
        }
        if (lastPullSequence == null && lastRefusalSequence == null) {
            return State.NEVER_PULLED;
        }
        boolean refusedLast = lastRefusalSequence != null
                && (lastPullSequence == null || lastRefusalSequence > lastPullSequence);
        if (refusedLast) {
            return State.REFUSED;
        }
        if (lastPullAt == null) {
            return State.NEVER_PULLED;
        }
        if (staleAfter != null && Duration.between(lastPullAt, now).compareTo(staleAfter) > 0) {
            return State.STALE;
        }
        return State.HEALTHY;
    }
}
