package com.authority.cc.pra.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.authority.cc.slo.application.OpsStatusReader;
import com.authority.cc.slo.domain.SloTargets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

class PraServiceTest {

    private static final SloTargets TARGETS = new SloTargets(99.5, 2000, 500, 300, 24, 90);
    private static final DateTimeFormatter BACKUP_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'");

    @TempDir
    Path directory;

    @Test
    void notConfiguredWhenDirectoryBlank() {
        PraService.PraStatus status = new PraService(new OpsStatusReader("", TARGETS, new ObjectMapper()), TARGETS).status();
        assertFalse(status.configured());
        assertEquals("NOT_CONFIGURED", status.state());
        assertNull(status.lastRun());
        assertTrue(status.recentRuns().isEmpty());
        assertEquals(24, status.plan().rpoHours());
        assertEquals(14400, status.plan().rtoSeconds());
        assertEquals(90, status.plan().restoreMaxAgeDays());
        assertEquals(3, status.checks().size());
        assertTrue(status.checks().stream().allMatch(check -> "WARN".equals(check.status())));
    }

    @Test
    void degradedUntilBackupRunAndRestoreAreFreshThenOk() throws Exception {
        PraService service = new PraService(new OpsStatusReader(directory.toString(), TARGETS, new ObjectMapper()), TARGETS);
        PraService.PraStatus empty = service.status();
        assertTrue(empty.configured());
        assertEquals("DEGRADED", empty.state());
        assertEquals("MISSING", empty.backup().status());
        assertEquals("MISSING", empty.restore().status());
        assertNull(empty.lastRun());
        assertEquals("WARN", statusOf(empty, "BACKUP_FRESHNESS"));
        assertEquals(3, empty.checks().stream().filter(item -> "WARN".equals(item.status())).count());

        writeBackup(Instant.now().minusSeconds(600));
        writeRun("run-1", Instant.now().minusSeconds(600), "OK", null);
        PraService.PraStatus noRestore = service.status();
        assertEquals("DEGRADED", noRestore.state());
        assertEquals("OK", noRestore.backup().status());
        assertEquals("OK", noRestore.lastRun().status());
        assertEquals("OK", statusOf(noRestore, "BACKUP_FRESHNESS"));
        assertEquals("OK", statusOf(noRestore, "SCHEDULED_BACKUP"));
        assertEquals("WARN", statusOf(noRestore, "RESTORE_DRILL"));

        Files.writeString(
                directory.resolve("restore-recent.json"),
                "{\"completedAt\":\"" + Instant.now().minusSeconds(300) + "\",\"durationSeconds\":18}");
        PraService.PraStatus healthy = service.status();
        assertEquals("OK", healthy.state());
        assertEquals("OK", healthy.restore().status());
        assertEquals(18, healthy.restore().durationSeconds());
        assertEquals(3, healthy.checks().stream().filter(item -> "OK".equals(item.status())).count());
        assertNotNull(healthy.lastRun());
        assertEquals(1, healthy.recentRuns().size());
    }

    @Test
    void failedRunMakesPraFailAndKeepsErrorCode() throws Exception {
        PraService service = new PraService(new OpsStatusReader(directory.toString(), TARGETS, new ObjectMapper()), TARGETS);
        writeBackup(Instant.now().minusSeconds(600));
        writeRestore(Instant.now().minusSeconds(300), 15);
        writeRun("run-ok", Instant.now().minusSeconds(600), "OK", null);
        assertEquals("OK", service.status().state());

        writeRun("run-failed", Instant.now().minusSeconds(60), "FAILED", "CHECKSUM_MISMATCH");
        PraService.PraStatus status = service.status();
        assertEquals("FAILED", status.state());
        assertEquals("FAILED", status.lastRun().status());
        assertEquals("CHECKSUM_MISMATCH", status.lastRun().errorCode());
        assertEquals("FAILED", statusOf(status, "SCHEDULED_BACKUP"));
        assertTrue(status.checks().stream()
                .anyMatch(check -> check.key().equals("SCHEDULED_BACKUP") && check.message().contains("CHECKSUM_MISMATCH")));
    }

    @Test
    void lockedRunDegradesWithoutFailing() throws Exception {
        PraService service = new PraService(new OpsStatusReader(directory.toString(), TARGETS, new ObjectMapper()), TARGETS);
        writeBackup(Instant.now().minusSeconds(600));
        writeRestore(Instant.now().minusSeconds(300), 15);
        writeRun("run-locked", Instant.now().minusSeconds(60), "LOCKED", "LOCKED");
        PraService.PraStatus status = service.status();
        assertEquals("DEGRADED", status.state());
        assertEquals("LOCKED", status.lastRun().status());
        assertEquals("WARN", statusOf(status, "SCHEDULED_BACKUP"));
    }

    @Test
    void breachingBackupOrRestoreFailsPra() throws Exception {
        PraService service = new PraService(new OpsStatusReader(directory.toString(), TARGETS, new ObjectMapper()), TARGETS);
        writeRun("run-ok", Instant.now().minusSeconds(60), "OK", null);
        writeRestore(Instant.now().minusSeconds(300), 15);
        writeBackup(Instant.now().minusSeconds(60 * 3600));
        PraService.PraStatus staleBackup = service.status();
        assertEquals("FAILED", staleBackup.state());
        assertEquals("BREACH", staleBackup.backup().status());
        assertEquals("FAILED", statusOf(staleBackup, "BACKUP_FRESHNESS"));

        Files.deleteIfExists(directory.resolve("backup.json"));
        writeBackup(Instant.now().minusSeconds(60));
        writeRestore(Instant.now().minusSeconds(300), 20000);
        PraService.PraStatus slowRestore = service.status();
        assertEquals("FAILED", slowRestore.state());
        assertEquals("BREACH", slowRestore.restore().status());
        assertEquals("FAILED", statusOf(slowRestore, "RESTORE_DRILL"));
    }

    private static String statusOf(PraService.PraStatus status, String key) {
        return status.checks().stream()
                .filter(item -> key.equals(item.key()))
                .map(PraService.PraCheck::status)
                .findFirst()
                .orElse("MISSING_CHECK");
    }

    private void writeBackup(Instant createdAt) throws Exception {
        String stamp = BACKUP_STAMP.format(createdAt.atOffset(ZoneOffset.UTC));
        Files.writeString(
                directory.resolve("cc-backup-test.json"),
                "{\"createdAt\":\"" + stamp + "\",\"file\":\"db.pgpa\",\"schemaVersion\":19}");
    }

    private void writeRestore(Instant completedAt, int durationSeconds) throws Exception {
        Files.writeString(
                directory.resolve("restore-test.json"),
                "{\"completedAt\":\"" + completedAt + "\",\"durationSeconds\":" + durationSeconds + "}");
    }

    private void writeRun(String runId, Instant startedAt, String status, String errorCode) throws Exception {
        String error = errorCode == null ? "null" : "\"" + errorCode + "\"";
        Files.writeString(
                directory.resolve("backup-run-" + runId + ".json"),
                "{\"runId\":\"" + runId + "\",\"startedAt\":\"" + startedAt + "\",\"status\":\"" + status
                        + "\",\"exitCode\":0,\"errorCode\":" + error + "}");
    }
}
