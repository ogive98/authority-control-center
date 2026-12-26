package com.authority.cc.pra.application;

import com.authority.cc.slo.application.OpsStatusReader;
import com.authority.cc.slo.domain.SloTargets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

/** Plan de reprise (PRA) : synthèse en lecture seule des sauvegardes, exécutions planifiées et exercices de restauration (L23, CC-ADR-033). */
@Service
public class PraService {

    public record PraPlan(int rpoHours, int rtoSeconds, int restoreMaxAgeDays) {}

    public record PraCheck(String key, String status, String message) {}

    public record PraStatus(
            Instant generatedAt,
            boolean configured,
            String state,
            PraPlan plan,
            OpsStatusReader.BackupStatus backup,
            OpsStatusReader.RestoreStatus restore,
            OpsStatusReader.BackupRun lastRun,
            List<OpsStatusReader.BackupRun> recentRuns,
            List<PraCheck> checks) {}

    private static final String OK = "OK";
    private static final String WARN = "WARN";
    private static final String FAILED = "FAILED";

    private final OpsStatusReader opsStatus;
    private final SloTargets targets;

    public PraService(OpsStatusReader opsStatus, SloTargets targets) {
        this.opsStatus = opsStatus;
        this.targets = targets;
    }

    public PraStatus status() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        OpsStatusReader.BackupStatus backup = opsStatus.backup(now);
        OpsStatusReader.RestoreStatus restore = opsStatus.restore(now);
        OpsStatusReader.BackupRunSummary runs = opsStatus.backupRuns();
        List<PraCheck> checks = new ArrayList<>();
        checks.add(backupCheck(backup));
        checks.add(scheduledRunCheck(runs));
        checks.add(restoreCheck(restore));
        String state = state(backup, checks);
        PraPlan plan = new PraPlan(
                targets.backupMaxAgeHours(), OpsStatusReader.RESTORE_MAX_DURATION_SECONDS, targets.restoreMaxAgeDays());
        return new PraStatus(
                now,
                backup.configured(),
                state,
                plan,
                backup,
                restore,
                runs.latest(),
                runs.recent(),
                checks);
    }

    private static String state(OpsStatusReader.BackupStatus backup, List<PraCheck> checks) {
        if (!backup.configured()) {
            return "NOT_CONFIGURED";
        }
        if (checks.stream().anyMatch(check -> FAILED.equals(check.status()))) {
            return "FAILED";
        }
        if (checks.stream().anyMatch(check -> WARN.equals(check.status()))) {
            return "DEGRADED";
        }
        return OK;
    }

    private static PraCheck backupCheck(OpsStatusReader.BackupStatus backup) {
        if (!backup.configured()) {
            return new PraCheck("BACKUP_FRESHNESS", WARN, "Backup status directory is not configured");
        }
        return switch (backup.status()) {
            case "OK" -> new PraCheck(
                    "BACKUP_FRESHNESS",
                    OK,
                    "Last backup is " + backup.ageHours() + " h old (max " + backup.maxAgeHours() + " h)");
            case "WARN" -> new PraCheck(
                    "BACKUP_FRESHNESS",
                    WARN,
                    "Last backup is " + backup.ageHours() + " h old (max " + backup.maxAgeHours() + " h)");
            case "MISSING" -> new PraCheck("BACKUP_FRESHNESS", WARN, "No backup manifest found");
            case "BREACH" -> new PraCheck(
                    "BACKUP_FRESHNESS",
                    FAILED,
                    "Last backup is " + backup.ageHours() + " h old (more than twice the max "
                            + backup.maxAgeHours() + " h)");
            default -> new PraCheck("BACKUP_FRESHNESS", WARN, "Backup status is " + backup.status());
        };
    }

    private static PraCheck scheduledRunCheck(OpsStatusReader.BackupRunSummary runs) {
        if (!runs.configured()) {
            return new PraCheck("SCHEDULED_BACKUP", WARN, "Scheduled backup manifests are not configured");
        }
        return switch (runs.status()) {
            case "OK" -> new PraCheck("SCHEDULED_BACKUP", OK, "Last scheduled backup succeeded");
            case "MISSING" -> new PraCheck("SCHEDULED_BACKUP", WARN, "No scheduled backup run manifest found");
            case "LOCKED" -> new PraCheck("SCHEDULED_BACKUP", WARN, "Last scheduled backup was skipped because a lock is held");
            case "FAILED" -> {
                String code = runs.latest() == null ? null : runs.latest().errorCode();
                yield new PraCheck(
                        "SCHEDULED_BACKUP",
                        FAILED,
                        code == null
                                ? "Last scheduled backup failed"
                                : "Last scheduled backup failed (" + code + ")");
            }
            default -> new PraCheck("SCHEDULED_BACKUP", WARN, "Scheduled backup status is " + runs.status());
        };
    }

    private static PraCheck restoreCheck(OpsStatusReader.RestoreStatus restore) {
        if (!restore.configured()) {
            return new PraCheck("RESTORE_DRILL", WARN, "Restore status directory is not configured");
        }
        return switch (restore.status()) {
            case "OK" -> new PraCheck(
                    "RESTORE_DRILL",
                    OK,
                    "Last restore exercise completed in " + restore.durationSeconds() + " s ("
                            + restore.ageDays() + " days ago)");
            case "WARN" -> new PraCheck(
                    "RESTORE_DRILL",
                    WARN,
                    "Last restore exercise is " + restore.ageDays() + " days old (max "
                            + restore.maxAgeDays() + " days)");
            case "MISSING" -> new PraCheck("RESTORE_DRILL", WARN, "No restore exercise manifest found");
            case "BREACH" -> new PraCheck(
                    "RESTORE_DRILL",
                    FAILED,
                    "Last restore exercise took " + restore.durationSeconds() + " s (max "
                            + restore.maxDurationSeconds() + " s)");
            default -> new PraCheck("RESTORE_DRILL", WARN, "Restore status is " + restore.status());
        };
    }
}
