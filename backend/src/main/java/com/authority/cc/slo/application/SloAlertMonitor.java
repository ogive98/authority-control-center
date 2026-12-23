package com.authority.cc.slo.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Journalise les alertes SLO actives (WARN/CRITICAL) pour les collecteurs de logs, sans attendre la console. */
@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SloAlertMonitor {

    private static final Logger log = LoggerFactory.getLogger(SloAlertMonitor.class);

    private final SloService slo;
    private volatile String lastSignature = "";

    public SloAlertMonitor(SloService slo) {
        this.slo = slo;
    }

    @Scheduled(fixedDelayString = "${cc.slo.evaluate-interval-ms:60000}", initialDelayString = "${cc.slo.evaluate-initial-delay-ms:15000}")
    public void evaluate() {
        try {
            var alerts = slo.overview("24h").alerts().stream()
                    .filter(alert -> !"INFO".equals(alert.severity()))
                    .toList();
            String signature = alerts.stream()
                    .map(alert -> alert.code() + ":" + alert.subjectId() + ":" + alert.severity())
                    .sorted()
                    .reduce("", (left, right) -> left + "|" + right);
            if (alerts.isEmpty()) {
                if (!lastSignature.isEmpty()) {
                    log.info("SLO_ALERTS_CLEARED");
                    lastSignature = "";
                }
                return;
            }
            if (signature.equals(lastSignature)) {
                return;
            }
            lastSignature = signature;
            for (var alert : alerts) {
                if ("CRITICAL".equals(alert.severity())) {
                    log.error("SLO_ALERT {} {} {}", alert.code(), alert.subjectId(), alert.message());
                } else {
                    log.warn("SLO_ALERT {} {} {}", alert.code(), alert.subjectId(), alert.message());
                }
            }
        } catch (RuntimeException ex) {
            log.warn("SLO alert evaluation failed", ex);
        }
    }
}
