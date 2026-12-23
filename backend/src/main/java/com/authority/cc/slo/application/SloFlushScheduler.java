package com.authority.cc.slo.application;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SloFlushScheduler {

    private final SloService slo;

    public SloFlushScheduler(SloService slo) {
        this.slo = slo;
    }

    @Scheduled(fixedDelayString = "${cc.slo.flush-interval-ms:30000}")
    public void flush() {
        slo.flush();
    }
}
