package com.authority.cc.slo.application;

import com.authority.cc.slo.application.OpsStatusReader.ExternalProbe;
import com.authority.cc.slo.application.OpsStatusReader.ExternalProbeSummary;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Synthèse en lecture seule des relevés de la sonde externe (L24, R-23/R-25). */
@Service
public class ExternalSupervisionService {

    public record ExternalSupervisionStatus(
            Instant generatedAt,
            boolean configured,
            String state,
            int maxAgeSeconds,
            int loadedProbes,
            ExternalProbe latest,
            List<ExternalProbe> recent,
            long probes24h,
            long up24h,
            long down24h,
            Double availabilityPercent24h,
            int consecutiveFailures,
            boolean stale) {}

    private final OpsStatusReader opsStatus;
    private final Duration maxAge;
    private final boolean required;

    public ExternalSupervisionService(
            OpsStatusReader opsStatus,
            @Value("${cc.slo.external-max-age:PT5M}") Duration maxAge,
            @Value("${cc.slo.external-required:false}") boolean required) {
        this.opsStatus = opsStatus;
        this.maxAge = maxAge;
        this.required = required;
    }

    public ExternalSupervisionStatus status(Instant now) {
        ExternalProbeSummary summary = opsStatus.externalProbes(now, maxAge, required);
        return new ExternalSupervisionStatus(
                now,
                summary.configured(),
                summary.state(),
                summary.maxAgeSeconds(),
                summary.loadedProbes(),
                summary.latest(),
                summary.recent(),
                summary.probes24h(),
                summary.up24h(),
                summary.down24h(),
                summary.availabilityPercent24h(),
                summary.consecutiveFailures(),
                summary.stale());
    }

    public ExternalSupervisionStatus status() {
        return status(Instant.now());
    }
}
