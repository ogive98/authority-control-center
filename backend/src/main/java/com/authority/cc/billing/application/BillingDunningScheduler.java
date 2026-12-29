package com.authority.cc.billing.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Relances automatiques planifiées (L27, CC-ADR-037), idempotentes par facture et niveau. */
@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class BillingDunningScheduler {

    private static final Logger log = LoggerFactory.getLogger(BillingDunningScheduler.class);

    private final BillingAdvancedService advanced;
    private final boolean enabled;

    public BillingDunningScheduler(
            BillingAdvancedService advanced,
            @Value("${cc.billing.dunning.enabled:true}") boolean enabled) {
        this.advanced = advanced;
        this.enabled = enabled;
    }

    @Scheduled(
            fixedDelayString = "${cc.billing.dunning.interval-ms:3600000}",
            initialDelayString = "${cc.billing.dunning.initial-delay-ms:60000}")
    public void run() {
        if (!enabled) {
            return;
        }
        try {
            int created = advanced.runDunningSchedule();
            if (created > 0) {
                log.info("Billing dunning scheduler created {} reminder(s)", created);
            }
        } catch (RuntimeException e) {
            log.warn("Billing dunning scheduler failed: {}", e.getMessage());
        }
    }
}
