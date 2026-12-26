package com.authority.cc.audit.application;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Scellement planifié de la tête du journal d'audit (L21, CC-ADR-031). */
@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class AuditAnchorScheduler {

    private final AuditAnchorService anchors;

    public AuditAnchorScheduler(AuditAnchorService anchors) {
        this.anchors = anchors;
    }

    @Scheduled(
            fixedDelayString = "${cc.audit-anchor.interval-ms:3600000}",
            initialDelayString = "${cc.audit-anchor.initial-delay-ms:60000}")
    public void seal() {
        anchors.sealScheduled();
    }
}
