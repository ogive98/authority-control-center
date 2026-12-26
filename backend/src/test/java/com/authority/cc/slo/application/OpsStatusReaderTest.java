package com.authority.cc.slo.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.authority.cc.slo.domain.SloTargets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

class OpsStatusReaderTest {

    private static final SloTargets TARGETS = new SloTargets(99.5, 2000, 500, 300, 24, 90);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'");

    @TempDir
    Path directory;

    @Test
    void notConfiguredWhenDirectoryBlank() {
        OpsStatusReader reader = new OpsStatusReader("", TARGETS, new ObjectMapper());
        OpsStatusReader.BackupStatus backup = reader.backup(Instant.now());
        OpsStatusReader.RestoreStatus restore = reader.restore(Instant.now());
        assertFalse(backup.configured());
        assertEquals("NOT_CONFIGURED", backup.status());
        assertFalse(restore.configured());
        assertEquals("NOT_CONFIGURED", restore.status());
        OpsStatusReader.BackupRunSummary runs = reader.backupRuns();
        assertFalse(runs.configured());
        assertEquals("NOT_CONFIGURED", runs.status());
        assertEquals(0, runs.totalRuns());
        assertTrue(runs.recent().isEmpty());
    }

    @Test
    void backupManifestFreshWarnAndBreach() throws Exception {
        OpsStatusReader reader = new OpsStatusReader(directory.toString(), TARGETS, new ObjectMapper());
        Instant now = Instant.parse("2026-12-23T12:00:00Z");
        assertEquals("MISSING", reader.backup(now).status());

        writeBackup("cc-backup-fresh.json", now.minus(1, ChronoUnit.HOURS));
        OpsStatusReader.BackupStatus fresh = reader.backup(now);
        assertEquals("OK", fresh.status());
        assertTrue(fresh.configured());
        assertEquals(1.0, fresh.ageHours());
        Files.delete(directory.resolve("cc-backup-fresh.json"));

        writeBackup("cc-backup-warn.json", now.minus(30, ChronoUnit.HOURS));
        assertEquals("WARN", reader.backup(now).status());
        Files.delete(directory.resolve("cc-backup-warn.json"));

        writeBackup("cc-backup-breach.json", now.minus(60, ChronoUnit.HOURS));
        OpsStatusReader.BackupStatus breach = reader.backup(now);
        assertEquals("BREACH", breach.status());
        assertEquals(60.0, breach.ageHours());
    }

    @Test
    void restoreManifestTracksAgeAndDuration() throws Exception {
        OpsStatusReader reader = new OpsStatusReader(directory.toString(), TARGETS, new ObjectMapper());
        Instant now = Instant.parse("2026-12-23T12:00:00Z");
        assertEquals("MISSING", reader.restore(now).status());

        Files.writeString(
                directory.resolve("restore-recent.json"),
                "{\"completedAt\":\"2026-12-23T11:59:00Z\",\"durationSeconds\":15}");
        OpsStatusReader.RestoreStatus recent = reader.restore(now);
        assertEquals("OK", recent.status());
        assertEquals(15, recent.durationSeconds());
        Files.delete(directory.resolve("restore-recent.json"));

        Files.writeString(
                directory.resolve("restore-old.json"),
                "{\"completedAt\":\"2026-08-01T10:00:00Z\",\"durationSeconds\":30}");
        assertEquals("WARN", reader.restore(now).status());
        Files.delete(directory.resolve("restore-old.json"));

        Files.writeString(
                directory.resolve("restore-slow.json"),
                "{\"completedAt\":\"2026-12-23T11:59:30Z\",\"durationSeconds\":20000}");
        OpsStatusReader.RestoreStatus slow = reader.restore(now);
        assertEquals("BREACH", slow.status());
        assertEquals(20000, slow.durationSeconds());
    }

    @Test
    void ignoresMalformedManifests() throws Exception {
        Files.writeString(directory.resolve("cc-backup-broken.json"), "{not-json");
        Files.writeString(directory.resolve("restore-broken.json"), "{\"completedAt\":\"bad\"}");
        Files.writeString(directory.resolve("backup-run-broken.json"), "{\"startedAt\":\"bad\",\"status\":\"OK\"}");
        Files.writeString(directory.resolve("backup-run-unknown.json"), "{\"startedAt\":\"2026-12-23T12:00:00Z\",\"status\":\"OTHER\"}");
        OpsStatusReader reader = new OpsStatusReader(directory.toString(), TARGETS, new ObjectMapper());
        Instant now = Instant.parse("2026-12-23T12:00:00Z");
        assertEquals("MISSING", reader.backup(now).status());
        assertEquals("MISSING", reader.restore(now).status());
        assertEquals("MISSING", reader.backupRuns().status());
        assertEquals(0, reader.backupRuns().totalRuns());
    }

    @Test
    void backupRunsTrackLatestStatusOrderingAndFields() throws Exception {
        OpsStatusReader reader = new OpsStatusReader(directory.toString(), TARGETS, new ObjectMapper());
        assertEquals("MISSING", reader.backupRuns().status());
        Files.writeString(
                directory.resolve("backup-run-a.json"),
                "{\"runId\":\"run-old\",\"startedAt\":\"2026-12-23T09:00:00Z\",\"finishedAt\":\"2026-12-23T09:00:02Z\","
                        + "\"status\":\"OK\",\"exitCode\":0,\"errorCode\":null,\"archiveFile\":\"old.pgpa\","
                        + "\"sha256\":\"abc\",\"sizeBytes\":1234,\"schemaVersion\":19,\"auditHeadSequence\":42,"
                        + "\"durationMs\":2000,\"checksumVerified\":true,\"retainedArchives\":2,\"prunedArchives\":0}");
        Files.writeString(
                directory.resolve("backup-run-b.json"),
                "{\"runId\":\"run-new\",\"startedAt\":\"2026-12-23T10:00:00Z\",\"finishedAt\":\"2026-12-23T10:00:01Z\","
                        + "\"status\":\"FAILED\",\"exitCode\":2,\"errorCode\":\"CHECKSUM_MISMATCH\",\"archiveFile\":\"new.pgpa\","
                        + "\"sha256\":null,\"sizeBytes\":null,\"schemaVersion\":19,\"auditHeadSequence\":43,"
                        + "\"durationMs\":1000,\"checksumVerified\":false,\"retainedArchives\":2,\"prunedArchives\":0}");
        OpsStatusReader.BackupRunSummary summary = reader.backupRuns();
        assertTrue(summary.configured());
        assertEquals("FAILED", summary.status());
        assertEquals(2, summary.totalRuns());
        assertEquals("run-new", summary.latest().runId());
        assertEquals("CHECKSUM_MISMATCH", summary.latest().errorCode());
        assertEquals(2, summary.latest().exitCode());
        assertFalse(summary.latest().checksumVerified());
        assertEquals(Long.valueOf(43), summary.latest().auditHeadSequence());
        assertEquals(Long.valueOf(1000), summary.latest().durationMs());
        assertEquals("run-new", summary.recent().get(0).runId());
        assertEquals("run-old", summary.recent().get(1).runId());
        assertEquals(Boolean.TRUE, summary.recent().get(1).checksumVerified());
        assertEquals(Long.valueOf(1234), summary.recent().get(1).sizeBytes());
    }

    @Test
    void backupRunSummaryIsLimitedToRecentTen() throws Exception {
        for (int i = 0; i < 12; i++) {
            String stamp = String.format("2026-12-23T10:%02d:00Z", i);
            Files.writeString(
                    directory.resolve("backup-run-" + i + ".json"),
                    "{\"runId\":\"run-" + i + "\",\"startedAt\":\"" + stamp + "\",\"status\":\"OK\"}");
        }
        OpsStatusReader.BackupRunSummary summary =
                new OpsStatusReader(directory.toString(), TARGETS, new ObjectMapper()).backupRuns();
        assertEquals(12, summary.totalRuns());
        assertEquals(10, summary.recent().size());
        assertEquals("run-11", summary.latest().runId());
        assertEquals("run-11", summary.recent().get(0).runId());
        assertEquals("run-2", summary.recent().get(9).runId());
    }

    private void writeBackup(String name, Instant createdAt) throws Exception {
        String stamp = STAMP.format(createdAt.atOffset(ZoneOffset.UTC));
        Files.writeString(
                directory.resolve(name),
                "{\"createdAt\":\"" + stamp + "\",\"file\":\"db.pgpa\",\"schemaVersion\":13}");
    }
}
