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

    private static final long MAX_MANIFEST_BYTES = 65_536;
    private static final int MAX_FILES = 200;
    private static final int MAX_RESTORE_DURATION_SECONDS = 4 * 3600;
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
                    false, "NOT_CONFIGURED", null, null, null, null, targets.restoreMaxAgeDays(), MAX_RESTORE_DURATION_SECONDS);
        }
        RestoreManifest latest = latestManifest("restore-", "completedAt").stream()
                .map(this::readRestoreManifest)
                .flatMap(java.util.Optional::stream)
                .max(Comparator.comparing(RestoreManifest::completedAt))
                .orElse(null);
        if (latest == null) {
            return new RestoreStatus(
                    true, "MISSING", null, null, null, null, targets.restoreMaxAgeDays(), MAX_RESTORE_DURATION_SECONDS);
        }
        double ageDays = Math.max(0, Duration.between(latest.completedAt(), now).toSeconds() / 86400.0);
        String status;
        if (latest.durationSeconds() > MAX_RESTORE_DURATION_SECONDS) {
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
                MAX_RESTORE_DURATION_SECONDS);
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

    private static String asString(Object value) {
        return value instanceof String text ? text : null;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private record BackupManifest(Instant createdAt, String file, Integer schemaVersion) {}

    private record RestoreManifest(Instant completedAt, int durationSeconds, String file) {}
}
