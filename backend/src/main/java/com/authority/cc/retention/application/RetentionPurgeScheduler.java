package com.authority.cc.retention.application;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Purge planifiée des données périssables (L20, CC-ADR-030). */
@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class RetentionPurgeScheduler {

    private final RetentionService retention;

    public RetentionPurgeScheduler(RetentionService retention) {
        this.retention = retention;
    }

    @Scheduled(
            fixedDelayString = "${cc.retention.purge-interval-ms:3600000}",
            initialDelayString = "${cc.retention.purge-initial-delay-ms:60000}")
    public void purge() {
        retention.purgeScheduled();
    }
}