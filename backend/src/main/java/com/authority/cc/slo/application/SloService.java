package com.authority.cc.slo.application;

import com.authority.cc.shared.error.ApiException;
import com.authority.cc.slo.domain.SloAggregate;
import com.authority.cc.slo.domain.SloEndpoint;
import com.authority.cc.slo.domain.SloMath;
import com.authority.cc.slo.domain.SloMinuteSample;
import com.authority.cc.slo.domain.SloStatus;
import com.authority.cc.slo.domain.SloTargets;
import com.authority.cc.slo.domain.SloWindow;
import com.authority.cc.slo.infrastructure.persistence.SloStore;
import com.authority.cc.slo.infrastructure.persistence.SloStore.AggregatedPoint;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Mesure continue des SLO : agrégation des observations et évaluation des alertes (CC-ADR-022). */
@Service
public class SloService {

    private static final Logger log = LoggerFactory.getLogger(SloService.class);

    public record WindowView(String key, Instant from, Instant to, int hours, long stepSeconds) {}

    public record TargetsView(
            double availabilityPercent,
            int loginP95Ms,
            int heartbeatP95Ms,
            int licenseP95Ms,
            double errorBudgetMinutes28d,
            int backupMaxAgeHours,
            int restoreMaxAgeDays) {}

    public record AvailabilityView(
            long samples,
            long errors,
            Double availabilityPercent,
            Double errorBudgetRemainingPercent,
            SloStatus status,
            double targetPercent) {}

    public record LatencyView(
            String endpoint,
            String method,
            String path,
            int targetP95Ms,
            Integer p50Ms,
            Integer p95Ms,
            Integer p99Ms,
            int maxMs,
            long requests,
            long errors,
            double errorRatePercent,
            SloStatus status) {}

    public record SeriesPoint(
            Instant at,
            Double availabilityPercent,
            Integer loginP95Ms,
            Integer heartbeatP95Ms,
            Integer licenseP95Ms,
            Long healthRequests,
            Long healthErrors) {}

    public record SloAlert(
            String code,
            String severity,
            String subjectType,
            String subjectId,
            String subjectLabel,
            Instant observedAt,
            String message) {}

    public record SloOverview(
            Instant generatedAt,
            WindowView window,
            TargetsView targets,
            AvailabilityView availability,
            List<LatencyView> latencies,
            List<SeriesPoint> series,
            OpsStatusReader.BackupStatus backup,
            OpsStatusReader.RestoreStatus restore,
            List<SloAlert> alerts) {}

    private final SloStore store;
    private final SloRecorder recorder;
    private final OpsStatusReader opsStatus;
    private final ExternalSupervisionService externalSupervision;
    private final SloTargets targets;
    private final Duration noDataAfter;
    private final int retentionDays;

    public SloService(
            SloStore store,
            SloRecorder recorder,
            OpsStatusReader opsStatus,
            ExternalSupervisionService externalSupervision,
            SloTargets targets,
            @Value("${cc.slo.no-data-after:PT10M}") Duration noDataAfter,
            @Value("${cc.slo.retention-days:35}") int retentionDays) {
        this.store = store;
        this.recorder = recorder;
        this.opsStatus = opsStatus;
        this.externalSupervision = externalSupervision;
        this.targets = targets;
        this.noDataAfter = noDataAfter;
        this.retentionDays = retentionDays;
    }

    public SloOverview overview(String windowParam) {
        SloWindow window;
        try {
            window = SloWindow.parse(windowParam == null || windowParam.isBlank() ? "24h" : windowParam);
        } catch (IllegalArgumentException ex) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Unsupported window (expected 1h, 24h, 7d or 28d)");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        Instant from = now.minus(window.duration());
        long step = window.stepSeconds();

        Map<Instant, Map<SloEndpoint, SloAggregate>> series = new TreeMap<>();
        for (AggregatedPoint point : store.aggregate(from, now, step)) {
            merge(series, point.bucketStart(), point.endpoint(), point.aggregate());
        }
        Map<Instant, Map<SloEndpoint, SloAggregate>> live = recorder.snapshot();
        for (Map.Entry<Instant, Map<SloEndpoint, SloAggregate>> entry : live.entrySet()) {
            if (entry.getKey().isBefore(from)) {
                continue;
            }
            Instant bucketStart = Instant.ofEpochSecond(
                    Math.floorDiv(entry.getKey().getEpochSecond(), step) * step);
            entry.getValue().forEach((endpoint, aggregate) -> merge(series, bucketStart, endpoint, aggregate));
        }

        Map<SloEndpoint, SloAggregate> totals = new EnumMap<>(SloEndpoint.class);
        for (Map<SloEndpoint, SloAggregate> byEndpoint : series.values()) {
            byEndpoint.forEach((endpoint, aggregate) -> totals.merge(endpoint, aggregate, SloAggregate::plus));
        }

        SloAggregate health = totals.getOrDefault(SloEndpoint.HEALTH, SloAggregate.empty());
        Double availability = SloMath.availabilityPercent(health);
        Double budgetRemaining =
                SloMath.errorBudgetRemainingPercent(availability, targets.availabilityPercent());
        AvailabilityView availabilityView = new AvailabilityView(
                health.requests(),
                health.errors(),
                availability == null ? null : SloMath.round2(availability),
                budgetRemaining == null ? null : SloMath.round2(budgetRemaining),
                SloMath.availabilityStatus(availability, targets.availabilityPercent()),
                targets.availabilityPercent());

        List<LatencyView> latencies = new ArrayList<>();
        for (SloEndpoint endpoint : List.of(SloEndpoint.LOGIN, SloEndpoint.HEARTBEAT, SloEndpoint.LICENSE)) {
            SloAggregate aggregate = totals.getOrDefault(endpoint, SloAggregate.empty());
            int targetMs = targets.p95TargetMs(endpoint);
            Integer p95 = aggregate.percentile(95);
            long observed = aggregate.requests() + aggregate.errors();
            double errorRate = observed == 0 ? 0.0 : aggregate.errors() * 100.0 / observed;
            latencies.add(new LatencyView(
                    endpoint.key(),
                    endpoint.method(),
                    endpoint.path(),
                    targetMs,
                    aggregate.percentile(50),
                    p95,
                    aggregate.percentile(99),
                    aggregate.maxMs(),
                    aggregate.requests(),
                    aggregate.errors(),
                    SloMath.round2(errorRate),
                    SloMath.latencyStatus(p95, targetMs)));
        }

        List<SeriesPoint> points = new ArrayList<>();
        for (Map.Entry<Instant, Map<SloEndpoint, SloAggregate>> entry : series.entrySet()) {
            Map<SloEndpoint, SloAggregate> byEndpoint = entry.getValue();
            SloAggregate healthPoint = byEndpoint.getOrDefault(SloEndpoint.HEALTH, SloAggregate.empty());
            Double availabilityPoint = SloMath.availabilityPercent(healthPoint);
            points.add(new SeriesPoint(
                    entry.getKey(),
                    availabilityPoint == null ? null : SloMath.round2(availabilityPoint),
                    p95(byEndpoint.get(SloEndpoint.LOGIN)),
                    p95(byEndpoint.get(SloEndpoint.HEARTBEAT)),
                    p95(byEndpoint.get(SloEndpoint.LICENSE)),
                    healthPoint.requests(),
                    healthPoint.errors()));
        }

        OpsStatusReader.BackupStatus backup = opsStatus.backup(now);
        OpsStatusReader.RestoreStatus restore = opsStatus.restore(now);
        OpsStatusReader.BackupRunSummary backupRuns = opsStatus.backupRuns();
        ExternalSupervisionService.ExternalSupervisionStatus external = externalSupervision.status(now);
        List<SloAlert> alerts =
                alerts(now, availabilityView, latencies, backup, restore, backupRuns, external);

        WindowView windowView = new WindowView(window.key(), from, now, window.hours(), step);
        TargetsView targetsView = new TargetsView(
                targets.availabilityPercent(),
                targets.loginP95Ms(),
                targets.heartbeatP95Ms(),
                targets.licenseP95Ms(),
                SloMath.round2(targets.errorBudgetMinutes28d()),
                targets.backupMaxAgeHours(),
                targets.restoreMaxAgeDays());
        return new SloOverview(
                now, windowView, targetsView, availabilityView, latencies, points, backup, restore, alerts);
    }

    private List<SloAlert> alerts(
            Instant now,
            AvailabilityView availability,
            List<LatencyView> latencies,
            OpsStatusReader.BackupStatus backup,
            OpsStatusReader.RestoreStatus restore,
            OpsStatusReader.BackupRunSummary backupRuns,
            ExternalSupervisionService.ExternalSupervisionStatus external) {
        List<SloAlert> alerts = new ArrayList<>();
        Instant latestHealth = latest(latestHealthBucket());
        if (latestHealth == null || latestHealth.isBefore(now.minus(noDataAfter))) {
            alerts.add(new SloAlert(
                    "SLO_NO_DATA",
                    "WARN",
                    "SLO",
                    "health",
                    "Health probe",
                    now,
                    latestHealth == null
                            ? "No health sample recorded yet"
                            : "No health sample for more than " + noDataAfter));
        }
        if (availability.status() == SloStatus.BREACH) {
            alerts.add(new SloAlert(
                    "SLO_AVAILABILITY_BREACH",
                    "CRITICAL",
                    "SLO",
                    "availability",
                    "Availability",
                    now,
                    "Availability " + availability.availabilityPercent() + "% below target "
                            + availability.targetPercent() + "%"));
        } else if (availability.status() == SloStatus.WARN) {
            alerts.add(new SloAlert(
                    "SLO_AVAILABILITY_BUDGET_LOW",
                    "WARN",
                    "SLO",
                    "availability",
                    "Availability",
                    now,
                    "Error budget remaining " + availability.errorBudgetRemainingPercent() + "%"));
        }
        for (LatencyView latency : latencies) {
            if (latency.status() == SloStatus.BREACH) {
                alerts.add(new SloAlert(
                        "SLO_LATENCY_BREACH",
                        "WARN",
                        "SLO",
                        latency.endpoint(),
                        "Latency " + latency.endpoint(),
                        now,
                        "p95 " + latency.p95Ms() + " ms above target " + latency.targetP95Ms() + " ms"));
            }
        }
        if (backup.configured()) {
            switch (backup.status()) {
                case "MISSING" -> alerts.add(new SloAlert(
                        "SLO_BACKUP_MISSING",
                        "WARN",
                        "OPS",
                        "backup",
                        "Backup",
                        now,
                        "No backup manifest found in CC_SLO_STATUS_DIR"));
                case "WARN" -> alerts.add(new SloAlert(
                        "SLO_BACKUP_STALE",
                        "WARN",
                        "OPS",
                        "backup",
                        "Backup",
                        now,
                        "Last backup is " + backup.ageHours() + " h old (max " + backup.maxAgeHours() + " h)"));
                case "BREACH" -> alerts.add(new SloAlert(
                        "SLO_BACKUP_STALE",
                        "CRITICAL",
                        "OPS",
                        "backup",
                        "Backup",
                        now,
                        "Last backup is " + backup.ageHours() + " h old (max " + backup.maxAgeHours() + " h)"));
                default -> {}
            }
        }
        if (restore.configured()) {
            switch (restore.status()) {
                case "MISSING" -> alerts.add(new SloAlert(
                        "SLO_RESTORE_NOT_MEASURED",
                        "INFO",
                        "OPS",
                        "restore",
                        "Restore",
                        now,
                        "No restore exercise manifest found in CC_SLO_STATUS_DIR"));
                case "WARN" -> alerts.add(new SloAlert(
                        "SLO_RESTORE_STALE",
                        "WARN",
                        "OPS",
                        "restore",
                        "Restore",
                        now,
                        "Last restore exercise is " + restore.ageDays() + " days old (max "
                                + restore.maxAgeDays() + " days)"));
                case "BREACH" -> alerts.add(new SloAlert(
                        "SLO_RESTORE_SLOW",
                        "WARN",
                        "OPS",
                        "restore",
                        "Restore",
                        now,
                        "Last restore took " + restore.durationSeconds() + " s (max "
                                + restore.maxDurationSeconds() + " s)"));
                default -> {}
            }
        }
        if (backupRuns.configured()) {
            switch (backupRuns.status()) {
                case "FAILED" -> {
                    String code = backupRuns.latest() == null ? null : backupRuns.latest().errorCode();
                    alerts.add(new SloAlert(
                            "SLO_BACKUP_RUN_FAILED",
                            "CRITICAL",
                            "OPS",
                            "backup-run",
                            "Scheduled backup",
                            now,
                            code == null
                                    ? "Last scheduled backup failed"
                                    : "Last scheduled backup failed (" + code + ")"));
                }
                case "LOCKED" -> alerts.add(new SloAlert(
                        "SLO_BACKUP_RUN_LOCKED",
                        "WARN",
                        "OPS",
                        "backup-run",
                        "Scheduled backup",
                        now,
                        "Last scheduled backup was skipped because a lock is held"));
                default -> {}
            }
        }
        if (external.configured()) {
            switch (external.state()) {
                case "MISSING" -> alerts.add(new SloAlert(
                        "SLO_EXTERNAL_PROBE_MISSING",
                        "WARN",
                        "OPS",
                        "external-probe",
                        "External probe",
                        now,
                        "No external probe manifest found in CC_SLO_STATUS_DIR"));
                case "DOWN" -> {
                    String detail = external.latest() == null
                            ? null
                            : external.latest().errorCode() != null
                                    ? external.latest().errorCode()
                                    : external.latest().httpStatus() != null
                                            ? "HTTP " + external.latest().httpStatus()
                                            : null;
                    alerts.add(new SloAlert(
                            "SLO_EXTERNAL_PROBE_DOWN",
                            "CRITICAL",
                            "OPS",
                            "external-probe",
                            "External probe",
                            now,
                            detail == null
                                    ? "External probe reported DOWN"
                                    : "External probe reported DOWN (" + detail + ")"));
                }
                case "STALE" -> alerts.add(new SloAlert(
                        "SLO_EXTERNAL_PROBE_STALE",
                        "WARN",
                        "OPS",
                        "external-probe",
                        "External probe",
                        now,
                        "No external probe result for more than " + external.maxAgeSeconds() + " s"));
                default -> {}
            }
        }
        return alerts;
    }

    private Instant latestHealthBucket() {
        Instant stored = store.latestBucket(SloEndpoint.HEALTH);
        Instant live = recorder.latestBucket(SloEndpoint.HEALTH);
        return latest(stored, live);
    }

    private static Instant latest(Instant first, Instant... others) {
        Instant winner = first;
        for (Instant candidate : others) {
            if (candidate != null && (winner == null || candidate.isAfter(winner))) {
                winner = candidate;
            }
        }
        return winner;
    }

    private static Integer p95(SloAggregate aggregate) {
        return aggregate == null ? null : aggregate.percentile(95);
    }

    private static void merge(
            Map<Instant, Map<SloEndpoint, SloAggregate>> series,
            Instant bucketStart,
            SloEndpoint endpoint,
            SloAggregate aggregate) {
        series.computeIfAbsent(bucketStart, ignored -> new EnumMap<>(SloEndpoint.class))
                .merge(endpoint, aggregate, SloAggregate::plus);
    }

    public void flush() {
        List<SloMinuteSample> drained = recorder.drainAll();
        if (!drained.isEmpty()) {
            try {
                store.upsert(drained);
            } catch (RuntimeException ex) {
                log.warn("SLO flush failed, keeping {} samples in memory", drained.size(), ex);
                recorder.restore(drained);
            }
        }
        try {
            store.deleteBefore(Instant.now().minus(Duration.ofDays(retentionDays)));
        } catch (RuntimeException ex) {
            log.warn("SLO retention purge failed", ex);
        }
    }

    @PreDestroy
    void shutdownFlush() {
        try {
            flush();
        } catch (RuntimeException ex) {
            log.warn("SLO final flush failed", ex);
        }
    }
}
