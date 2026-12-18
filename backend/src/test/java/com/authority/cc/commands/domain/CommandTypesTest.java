package com.authority.cc.commands.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CommandTypesTest {

    private static final Instant NOW = Instant.parse("2026-12-18T10:00:00Z");

    @Test
    void allowlistIsClosedAndExact() {
        assertEquals(
                List.of("HEALTH_CHECK", "SYNC_NOW", "COLLECT_TELEMETRY"), CommandTypes.ALLOWLIST);
        assertEquals("HEALTH_CHECK", CommandTypes.requireAllowed(" HEALTH_CHECK "));
        IllegalArgumentException shell = assertThrows(
                IllegalArgumentException.class, () -> CommandTypes.requireAllowed("EXEC_SHELL"));
        assertTrue(shell.getMessage().contains("not allowlisted"));
        assertThrows(IllegalArgumentException.class, () -> CommandTypes.requireAllowed(null));
        assertThrows(IllegalArgumentException.class, () -> CommandTypes.requireAllowed("health_check"));
    }

    @Test
    void healthCheckTakesNoParameters() {
        assertTrue(CommandTypes.normalizeParameters("HEALTH_CHECK", null).isEmpty());
        assertTrue(CommandTypes.normalizeParameters("HEALTH_CHECK", Map.of()).isEmpty());
        assertThrows(
                IllegalArgumentException.class,
                () -> CommandTypes.normalizeParameters("HEALTH_CHECK", Map.of("command", "whoami")));
    }

    @Test
    void syncNowValidatesScopeOnly() {
        assertEquals(Map.of(), CommandTypes.normalizeParameters("SYNC_NOW", null));
        assertEquals(
                Map.of("scope", "LICENSE"),
                CommandTypes.normalizeParameters("SYNC_NOW", Map.of("scope", "LICENSE")));
        assertThrows(
                IllegalArgumentException.class,
                () -> CommandTypes.normalizeParameters("SYNC_NOW", Map.of("scope", "EVERYTHING")));
        assertThrows(
                IllegalArgumentException.class,
                () -> CommandTypes.normalizeParameters("SYNC_NOW", Map.of("scope", 1)));
        Map<String, Object> extra = new HashMap<>();
        extra.put("scope", "ALL");
        extra.put("shell", "ls");
        assertThrows(
                IllegalArgumentException.class, () -> CommandTypes.normalizeParameters("SYNC_NOW", extra));
    }

    @Test
    void collectTelemetryValidatesIncludeMetricsBoolean() {
        assertEquals(
                Map.of("includeMetrics", false),
                CommandTypes.normalizeParameters("COLLECT_TELEMETRY", Map.of("includeMetrics", false)));
        assertEquals(
                Map.of("includeMetrics", true),
                CommandTypes.normalizeParameters("COLLECT_TELEMETRY", Map.of("includeMetrics", true)));
        assertThrows(
                IllegalArgumentException.class,
                () -> CommandTypes.normalizeParameters("COLLECT_TELEMETRY", Map.of("includeMetrics", "yes")));
        assertThrows(
                IllegalArgumentException.class,
                () -> CommandTypes.normalizeParameters("COLLECT_TELEMETRY", Map.of("path", "/etc/passwd")));
    }

    @Test
    void effectiveStatusDerivesExpiredForOpenCommandsOnly() {
        Instant expires = NOW.plusSeconds(60);
        assertEquals("ISSUED", CommandTypes.effectiveStatus("ISSUED", expires, NOW));
        assertEquals("DELIVERED", CommandTypes.effectiveStatus("DELIVERED", expires, NOW));
        assertEquals("EXPIRED", CommandTypes.effectiveStatus("ISSUED", expires, expires));
        assertEquals("EXPIRED", CommandTypes.effectiveStatus("DELIVERED", expires, expires.plusSeconds(1)));
        assertEquals("SUCCEEDED", CommandTypes.effectiveStatus("SUCCEEDED", expires, expires.plusSeconds(1)));
        assertEquals("FAILED", CommandTypes.effectiveStatus("FAILED", expires, expires.plusSeconds(1)));
        assertEquals("CANCELLED", CommandTypes.effectiveStatus("CANCELLED", expires, expires.plusSeconds(1)));
        assertTrue(CommandTypes.isTerminal("EXPIRED"));
        assertTrue(CommandTypes.isTerminal("SUCCEEDED"));
        assertTrue(!CommandTypes.isTerminal("ISSUED"));
        assertTrue(!CommandTypes.isTerminal("DELIVERED"));
    }
}
