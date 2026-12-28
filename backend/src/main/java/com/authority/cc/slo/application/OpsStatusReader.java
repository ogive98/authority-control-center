package com.authority.cc.slo.application;

import com.authority.cc.slo.domain.SloTargets;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Lit les manifestes non secrets de sauvegarde et de restauration déposés dans CC_SLO_STATUS_DIR. */
@Component
public class OpsStatusReader {

    public record BackupStatus(
            boolean configured,
            String status,
            Instant lastBackupAt,
            Double ageHours,
            String file,
            Integer schemaVersion,
            int maxAgeHours) {}

    public record RestoreStatus(
            boolean configured,
            String status,
            Instant lastRestoreAt,
            Double ageDays,
            Integer durationSeconds,
            String file,
            int maxAgeDays,
            int maxDurationSeconds) {}

    public record BackupRun(
            String runId,
            Instant startedAt,
            Instant finishedAt,
            String status,
            Integer exitCode,
            String errorCode,
            String archiveFile,
            String sha256,
            Long sizeBytes,
            Integer schemaVersion,
            Long auditHeadSequence,
            Long durationMs,
            Boolean checksumVerified,
            Integer retainedArchives,
            Integer prunedArchives) {}

    public record BackupRunSummary(
            boolean configured, String status, int totalRuns, BackupRun latest, List<BackupRun> recent) {}

    public record ExternalProbe(
            String runId,
            String probeId,
            Instant checkedAt,
            Instant finishedAt,
            String status,
            Integer httpStatus,
            Integer latencyMs,
            String errorCode,
            String target,
            String heartbeatStatus) {}

    public record ExternalProbeSummary(
            boolean configured,
            String state,
            int loadedProbes,
            ExternalProbe latest,
            List<ExternalProbe> recent,
            long probes24h,
            long up24h,
            long down24h,
            Double availabilityPercent24h,
            int consecutiveFailures,
            int maxAgeSeconds,
            boolean stale) {}

    private static final long MAX_MANIFEST_BYTES = 65_536;
    private static final int MAX_FILES = 200;
    private static final int MAX_EXTERNAL_FILES = 2_880;
    private static final int EXTERNAL_RECENT = 20;
    public static final int RESTORE_MAX_DURATION_SECONDS = 4 * 3600;
    private static final DateTimeFormatter BACKUP_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'");

    private final String directory;
    private final SloTargets targets;
    private final ObjectMapper json;

    public OpsStatusReader(
            @Value("${cc.slo.ops-status-dir:}") String directory,
            SloTargets targets,
            ObjectMapper json) {
        this.directory = directory == null ? "" : directory.trim();
        this.targets = targets;
        this.json = json;
    }

    public BackupStatus backup(Instant now) {
        if (directory.isBlank()) {
            return new BackupStatus(false, "NOT_CONFIGURED", null, null, null, null, targets.backupMaxAgeHours());
        }
        BackupManifest latest = latestManifest("cc-backup-", "createdAt").stream()
                .map(this::readBackupManifest)
                .flatMap(java.util.Optional::stream)
                .max(Comparator.comparing(BackupManifest::createdAt))
                .orElse(null);
        if (latest == null) {
            return new BackupStatus(true, "MISSING", null, null, null, null, targets.backupMaxAgeHours());
        }
        double ageHours = Math.max(0, Duration.between(latest.createdAt(), now).toSeconds() / 3600.0);
        String status;
        if (ageHours > targets.backupMaxAgeHours() * 2.0) {
            status = "BREACH";
        } else if (ageHours > targets.backupMaxAgeHours()) {
            status = "WARN";
        } else {
            status = "OK";
        }
        return new BackupStatus(
                true,
                status,
                latest.createdAt(),
                round2(ageHours),
                latest.file(),
                latest.schemaVersion(),
                targets.backupMaxAgeHours());
    }

    public RestoreStatus restore(Instant now) {
        if (directory.isBlank()) {
            return new RestoreStatus(
                    false, "NOT_CONFIGURED", null, null, null, null, targets.restoreMaxAgeDays(), RESTORE_MAX_DURATION_SECONDS);
        }
        RestoreManifest latest = latestManifest("restore-", "completedAt").stream()
                .map(this::readRestoreManifest)
                .flatMap(java.util.Optional::stream)
                .max(Comparator.comparing(RestoreManifest::completedAt))
                .orElse(null);
        if (latest == null) {
            return new RestoreStatus(
                    true, "MISSING", null, null, null, null, targets.restoreMaxAgeDays(), RESTORE_MAX_DURATION_SECONDS);
        }
        double ageDays = Math.max(0, Duration.between(latest.completedAt(), now).toSeconds() / 86400.0);
        String status;
        if (latest.durationSeconds() > RESTORE_MAX_DURATION_SECONDS) {
            status = "BREACH";
        } else if (ageDays > targets.restoreMaxAgeDays()) {
            status = "WARN";
        } else {
            status = "OK";
        }
        return new RestoreStatus(
                true,
                status,
                latest.completedAt(),
                round2(ageDays),
                latest.durationSeconds(),
                latest.file(),
                targets.restoreMaxAgeDays(),
                RESTORE_MAX_DURATION_SECONDS);
    }

    public BackupRunSummary backupRuns() {
        if (directory.isBlank()) {
            return new BackupRunSummary(false, "NOT_CONFIGURED", 0, null, List.of());
        }
        List<BackupRun> runs = latestManifest("backup-run-", "startedAt").stream()
                .map(this::readBackupRunManifest)
                .flatMap(java.util.Optional::stream)
                .sorted(Comparator.comparing(BackupRun::startedAt)
                        .reversed()
                        .thenComparing(BackupRun::runId, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
        if (runs.isEmpty()) {
            return new BackupRunSummary(true, "MISSING", 0, null, List.of());
        }
        return new BackupRunSummary(
                true,
                runs.get(0).status(),
                runs.size(),
                runs.get(0),
                List.copyOf(runs.subList(0, Math.min(10, runs.size()))));
    }

    public ExternalProbeSummary externalProbes(Instant now, Duration maxAge, boolean required) {
        Duration effectiveMaxAge = maxAge == null || maxAge.isNegative() || maxAge.isZero() ? Duration.ofMinutes(5) : maxAge;
        int maxAgeSeconds = (int) effectiveMaxAge.toSeconds();
        if (directory.isBlank()) {
            return new ExternalProbeSummary(
                    false, "NOT_CONFIGURED", 0, null, List.of(), 0, 0, 0, null, 0, maxAgeSeconds, false);
        }
        List<ExternalProbe> probes = externalManifestPaths().stream()
                .map(this::readExternalProbe)
                .flatMap(java.util.Optional::stream)
                .sorted(Comparator.comparing(ExternalProbe::checkedAt)
                        .reversed()
                        .thenComparing(ExternalProbe::runId, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
        if (probes.isEmpty()) {
            String state = required ? "MISSING" : "NOT_CONFIGURED";
            return new ExternalProbeSummary(
                    required, state, 0, null, List.of(), 0, 0, 0, null, 0, maxAgeSeconds, false);
        }
        ExternalProbe latest = probes.get(0);
        Instant dayAgo = now.minus(Duration.ofHours(24));
        long probes24h = 0;
        long up24h = 0;
        long down24h = 0;
        for (ExternalProbe probe : probes) {
            if (!probe.checkedAt().isBefore(dayAgo)) {
                probes24h++;
                if ("UP".equals(probe.status())) {
                    up24h++;
                } else {
                    down24h++;
                }
            }
        }
        Double availability = probes24h == 0 ? null : round2(up24h * 100.0 / probes24h);
        int consecutiveFailures = 0;
        for (ExternalProbe probe : probes) {
            if ("DOWN".equals(probe.status())) {
                consecutiveFailures++;
            } else {
                break;
            }
        }
        long ageSeconds = Math.max(0, Duration.between(latest.checkedAt(), now).toSeconds());
        boolean stale = ageSeconds > maxAgeSeconds;
        String state;
        if ("DOWN".equals(latest.status())) {
            state = "DOWN";
        } else if (stale) {
            state = "STALE";
        } else {
            state = "UP";
        }
        return new ExternalProbeSummary(
                true,
                state,
                probes.size(),
                latest,
                List.copyOf(probes.subList(0, Math.min(EXTERNAL_RECENT, probes.size()))),
                probes24h,
                up24h,
                down24h,
                availability,
                consecutiveFailures,
                maxAgeSeconds,
                stale);
    }

    private List<Path> externalManifestPaths() {
        Path root = Path.of(directory);
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(root)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(path -> {
                        String name = path.getFileName().toString();
                        return name.startsWith("external-probe-") && name.endsWith(".json");
                    })
                    .sorted(Comparator.comparing(path -> path.getFileName().toString(), Comparator.reverseOrder()))
                    .limit(MAX_EXTERNAL_FILES)
                    .toList();
        } catch (IOException ex) {
            return List.of();
        }
    }

    private java.util.Optional<ExternalProbe> readExternalProbe(Path path) {
        Map<?, ?> data = readMap(path);
        if (data == null) {
            return java.util.Optional.empty();
        }
        Instant checkedAt = parseInstant(data.get("checkedAt"));
        String status = asString(data.get("status"));
        if (checkedAt == null || !("UP".equals(status) || "DOWN".equals(status))) {
            return java.util.Optional.empty();
        }
        String runId = asString(data.get("runId"));
        if (runId == null || runId.isBlank()) {
            String name = path.getFileName().toString();
            runId = name.substring("external-probe-".length(), name.length() - ".json".length());
        }
        String probeId = asString(data.get("probeId"));
        if (probeId == null || probeId.isBlank()) {
            probeId = "default";
        }
        Integer latencyMs = asInteger(data.get("latencyMs"));
        if (latencyMs != null && latencyMs < 0) {
            latencyMs = null;
        }
        Integer httpStatus = asInteger(data.get("httpStatus"));
        if (httpStatus != null && (httpStatus < 0 || httpStatus > 999)) {
            httpStatus = null;
        }
        return java.util.Optional.of(new ExternalProbe(
                runId,
                probeId,
                checkedAt,
                parseInstant(data.get("finishedAt")),
                status,
                httpStatus,
                latencyMs,
                asString(data.get("errorCode")),
                asString(data.get("target")),
                asString(data.get("heartbeatStatus"))));
    }

    private List<Path> latestManifest(String prefix, String ignoredField) {
        Path root = Path.of(directory);
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(root)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(path -> {
                        String name = path.getFileName().toString();
                        return name.startsWith(prefix) && name.endsWith(".json");
                    })
                    .limit(MAX_FILES)
                    .toList();
        } catch (IOException ex) {
            return List.of();
        }
    }

    private java.util.Optional<BackupManifest> readBackupManifest(Path path) {
        Map<?, ?> data = readMap(path);
        if (data == null) {
            return java.util.Optional.empty();
        }
        Instant createdAt = parseBackupStamp(data.get("createdAt"));
        if (createdAt == null) {
            return java.util.Optional.empty();
        }
        Integer schemaVersion = asInteger(data.get("schemaVersion"));
        String file = asString(data.get("file"));
        return java.util.Optional.of(new BackupManifest(createdAt, file, schemaVersion));
    }

    private java.util.Optional<RestoreManifest> readRestoreManifest(Path path) {
        Map<?, ?> data = readMap(path);
        if (data == null) {
            return java.util.Optional.empty();
        }
        Instant completedAt = parseInstant(data.get("completedAt"));
        Integer durationSeconds = asInteger(data.get("durationSeconds"));
        if (completedAt == null || durationSeconds == null || durationSeconds < 0) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(new RestoreManifest(completedAt, durationSeconds, asString(data.get("file"))));
    }

    private java.util.Optional<BackupRun> readBackupRunManifest(Path path) {
        Map<?, ?> data = readMap(path);
        if (data == null) {
            return java.util.Optional.empty();
        }
        Instant startedAt = parseInstant(data.get("startedAt"));
        String status = asString(data.get("status"));
        if (startedAt == null || !("OK".equals(status) || "FAILED".equals(status) || "LOCKED".equals(status))) {
            return java.util.Optional.empty();
        }
        String runId = asString(data.get("runId"));
        if (runId == null || runId.isBlank()) {
            String name = path.getFileName().toString();
            runId = name.substring("backup-run-".length(), name.length() - ".json".length());
        }
        Long durationMs = asLong(data.get("durationMs"));
        if (durationMs != null && durationMs < 0) {
            durationMs = null;
        }
        return java.util.Optional.of(new BackupRun(
                runId,
                startedAt,
                parseInstant(data.get("finishedAt")),
                status,
                asInteger(data.get("exitCode")),
                asString(data.get("errorCode")),
                asString(data.get("archiveFile")),
                asString(data.get("sha256")),
                asLong(data.get("sizeBytes")),
                asInteger(data.get("schemaVersion")),
                asLong(data.get("auditHeadSequence")),
                durationMs,
                asBoolean(data.get("checksumVerified")),
                asInteger(data.get("retainedArchives")),
                asInteger(data.get("prunedArchives"))));
    }

    private Map<?, ?> readMap(Path path) {
        try {
            if (Files.size(path) > MAX_MANIFEST_BYTES) {
                return null;
            }
            return json.readValue(Files.readString(path), Map.class);
        } catch (IOException | RuntimeException ex) {
            return null;
        }
    }

    private static Instant parseBackupStamp(Object value) {
        if (!(value instanceof String text) || text.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(text, BACKUP_STAMP).toInstant(ZoneOffset.UTC);
        } catch (DateTimeParseException ex) {
            return parseInstant(value);
        }
    }

    private static Instant parseInstant(Object value) {
        if (!(value instanceof String text) || text.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException ex) {
            return null;
        }
    }

    private static Integer asInteger(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text) {
            try {
                return Integer.parseInt(text.trim());
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        return null;
    }

    private static Long asLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        return null;
    }

    private static Boolean asBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof String text) {
            if ("true".equalsIgnoreCase(text.trim())) {
                return true;
            }
            if ("false".equalsIgnoreCase(text.trim())) {
                return false;
            }
        }
        return null;
    }

    private static String asString(Object value) {
        return value instanceof String text ? text : null;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private record BackupManifest(Instant createdAt, String file, Integer schemaVersion) {}

    private record RestoreManifest(Instant completedAt, int durationSeconds, String file) {}
}
