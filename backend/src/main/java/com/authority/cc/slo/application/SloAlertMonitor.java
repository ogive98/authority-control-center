package com.authority.cc.slo.application;

import com.authority.cc.alerts.application.AlertService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Journalise les alertes SLO actives (WARN/CRITICAL) et les pousse vers les canaux configurés (CC-ADR-025). */
@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SloAlertMonitor {

    private static final Logger log = LoggerFactory.getLogger(SloAlertMonitor.class);

    private final SloService slo;
    private final AlertService alerts;
    private volatile String lastSignature = "";

    public SloAlertMonitor(SloService slo, AlertService alerts) {
        this.slo = slo;
        this.alerts = alerts;
    }

    @Scheduled(fixedDelayString = "${cc.slo.evaluate-interval-ms:60000}", initialDelayString = "${cc.slo.evaluate-initial-delay-ms:15000}")
    public void evaluate() {
        try {
            var active = slo.overview("24h").alerts().stream()
                    .filter(alert -> !"INFO".equals(alert.severity()))
                    .toList();
            try {
                alerts.dispatch(active);
            } catch (RuntimeException ex) {
                log.warn("Alert channel dispatch failed", ex);
            }
            String signature = active.stream()
                    .map(alert -> alert.code() + ":" + alert.subjectId() + ":" + alert.severity())
                    .sorted()
                    .reduce("", (left, right) -> left + "|" + right);
            if (active.isEmpty()) {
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
            for (var alert : active) {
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
