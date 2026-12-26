package com.authority.cc.supervision.application;

import com.authority.cc.agent.application.BootstrapDiagnosticsService;
import com.authority.cc.agent.application.BootstrapDiagnosticsService.FleetBootstrap;
import com.authority.cc.agent.domain.BootstrapDiagnostics;
import com.authority.cc.editions.domain.EditionCodes;
import com.authority.cc.licensing.application.SigningKeyService;
import com.authority.cc.licensing.application.SigningKeyService.RotationStatus;
import com.authority.cc.shared.error.ApiException;
import com.authority.cc.supervision.domain.ConnectionStates;
import com.authority.cc.supervision.domain.SupervisionMetrics;
import com.authority.cc.supervision.infrastructure.persistence.SupervisionStore;
import com.authority.cc.supervision.infrastructure.persistence.SupervisionStore.CommandAlertRow;
import com.authority.cc.supervision.infrastructure.persistence.SupervisionStore.CommandLatencies;
import com.authority.cc.supervision.infrastructure.persistence.SupervisionStore.ConnectionRow;
import com.authority.cc.supervision.infrastructure.persistence.SupervisionStore.DailyTerminalRow;
import com.authority.cc.supervision.infrastructure.persistence.SupervisionStore.OperationRow;
import com.authority.cc.supervision.infrastructure.persistence.SupervisionStore.OperationTotals;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Supervision en lecture seule : états de connexion, activité commandes et historique d'opérations dérivés. */
@Service
public class SupervisionService {

    private static final List<String> COMMAND_STATUSES =
            List.of("ISSUED", "DELIVERED", "SUCCEEDED", "FAILED", "EXPIRED", "CANCELLED");
    private static final List<String> RISK_LEVELS = List.of("L0", "L1", "L2", "L3");
    private static final List<String> HEALTH_LEVELS = List.of("OK", "DEGRADED", "FAILING", "UNKNOWN");
    private static final Pattern OPERATION_TYPE_PATTERN = Pattern.compile("^[A-Z][A-Z0-9_]{1,39}$");
    private static final int ALERT_LIMIT_PER_KIND = 20;
    private static final int DAILY_WINDOW_DAYS = 7;

    private final SupervisionStore store;
    private final BootstrapDiagnosticsService bootstrapDiagnostics;
    private final SigningKeyService signingKeys;
    private final Duration staleAfter;
    private final Duration offlineAfter;
    private final Duration expiringWindow;

    public SupervisionService(
            SupervisionStore store,
            BootstrapDiagnosticsService bootstrapDiagnostics,
            SigningKeyService signingKeys,
            @Value("${cc.telemetry.stale-after:PT2M}") Duration staleAfter,
            @Value("${cc.telemetry.offline-after:PT5M}") Duration offlineAfter,
            @Value("${cc.supervision.command-expiring-window:PT5M}") Duration expiringWindow) {
        this.store = store;
        this.bootstrapDiagnostics = bootstrapDiagnostics;
        this.signingKeys = signingKeys;
        this.staleAfter = staleAfter;
        this.offlineAfter = offlineAfter;
        this.expiringWindow = expiringWindow;
    }

    public SupervisionOverview overview(String rawEdition) {
        String edition = normalizeEdition(rawEdition);
        Instant now = now();
        List<DerivedConnection> connections = deriveAll(store.connectionRows(edition), now);
        return new SupervisionOverview(
                now,
                edition,
                thresholds(),
                summarizeConnections(connections),
                summarizeCommands(edition, now),
                summarizeOperations(edition, now),
                buildAlerts(connections, edition, now));
    }

    public ConnectionsPage connections(String rawEdition, String rawState, String rawCursor, int limit) {
        String edition = normalizeEdition(rawEdition);
        String stateFilter = normalizeState(rawState);
        CursorKey cursor = parseCursor(rawCursor);
        Instant now = now();
        int bounded = Math.max(1, Math.min(limit, 100));
        List<DerivedConnection> rows = new ArrayList<>(deriveAll(store.connectionRows(edition), now));
        rows.sort(Comparator.comparing(DerivedConnection::sortAt)
                .thenComparing(c -> c.row().installationId())
                .reversed());
        List<ConnectionView> page = new ArrayList<>();
        DerivedConnection lastOfPage = null;
        boolean hasMore = false;
        for (DerivedConnection c : rows) {
            if (stateFilter != null && !stateFilter.equals(c.state().name())) {
                continue;
            }
            if (cursor != null && !isAfterCursor(c.sortAt(), c.row().installationId(), cursor)) {
                continue;
            }
            if (page.size() == bounded) {
                hasMore = true;
                break;
            }
            page.add(toView(c));
            lastOfPage = c;
        }
        String nextCursor = hasMore && lastOfPage != null
                ? formatCursor(lastOfPage.sortAt(), lastOfPage.row().installationId())
                : null;
        return new ConnectionsPage(now, edition, thresholds(), page, nextCursor);
    }

    public OperationsPage operations(
            String rawEdition, String rawType, String rawRiskLevel, String rawCursor, int limit) {
        String edition = normalizeEdition(rawEdition);
        String type = normalizeOperationType(rawType);
        String riskLevel = normalizeRiskLevel(rawRiskLevel);
        CursorKey cursor = parseCursor(rawCursor);
        int bounded = Math.max(1, Math.min(limit, 100));
        List<OperationRow> rows = new ArrayList<>(store.operationRows(edition, type, riskLevel));
        rows.sort(Comparator.comparing(OperationRow::requestedAt)
                .thenComparing(OperationRow::id)
                .reversed());
        List<OperationRow> kept = new ArrayList<>();
        for (OperationRow row : rows) {
            if (cursor != null && !isAfterCursor(row.requestedAt(), row.id(), cursor)) {
                continue;
            }
            if (kept.size() == bounded + 1) {
                break;
            }
            kept.add(row);
        }
        boolean hasMore = kept.size() > bounded;
        List<OperationView> items = new ArrayList<>();
        for (int i = 0; i < kept.size() && i < bounded; i++) {
            items.add(toOperationView(kept.get(i)));
        }
        String nextCursor = null;
        if (hasMore && !items.isEmpty()) {
            OperationRow last = kept.get(bounded - 1);
            nextCursor = formatCursor(last.requestedAt(), last.id());
        }
        return new OperationsPage(now(), edition, items, nextCursor);
    }

    private List<DerivedConnection> deriveAll(List<ConnectionRow> rows, Instant now) {
        List<DerivedConnection> out = new ArrayList<>(rows.size());
        for (ConnectionRow row : rows) {
            out.add(derive(row, now));
        }
        return out;
    }

    private DerivedConnection derive(ConnectionRow row, Instant now) {
        Instant lastContactAt = latest(row.lastSeenAt(), latest(row.telemetryReceivedAt(), row.registryReceivedAt()));
        ConnectionStates state = ConnectionStates.derive(
                row.installationStatus(), lastContactAt, now, staleAfter, offlineAfter);
        String health = row.telemetryHealth() != null
                ? row.telemetryHealth()
                : (row.lastHealth() != null ? row.lastHealth() : "UNKNOWN");
        String appVersion =
                row.telemetryAppVersion() != null ? row.telemetryAppVersion() : row.installationAppVersion();
        Long clockSkewMs =
                row.telemetryClockSkewMs() != null ? row.telemetryClockSkewMs() : row.lastClockSkewMs();
        Long ageSeconds = lastContactAt == null
                ? null
                : Math.max(0, Duration.between(lastContactAt, now).toSeconds());
        Instant sortAt = lastContactAt != null ? lastContactAt : row.enrolledAt();
        return new DerivedConnection(row, state, health, appVersion, clockSkewMs, lastContactAt, ageSeconds, sortAt);
    }

    private ConnectionSummary summarizeConnections(List<DerivedConnection> connections) {
        int active = 0;
        int revoked = 0;
        Map<String, Integer> byState = zeroFill(
                java.util.Arrays.stream(ConnectionStates.values()).map(Enum::name).toList());
        Map<String, Integer> byHealth = zeroFill(HEALTH_LEVELS);
        for (DerivedConnection c : connections) {
            if ("ACTIVE".equals(c.row().installationStatus())) {
                active++;
            }
            if ("REVOKED".equals(c.row().installationStatus())) {
                revoked++;
            }
            byState.merge(c.state().name(), 1, Integer::sum);
            byHealth.merge(c.health(), 1, Integer::sum);
        }
        return new ConnectionSummary(connections.size(), active, revoked, byState, byHealth);
    }

    private CommandSummary summarizeCommands(String edition, Instant now) {
        Map<String, Integer> byStatus = zeroFill(COMMAND_STATUSES);
        byStatus.putAll(store.commandCountsByStatus(edition));
        int succeeded = byStatus.getOrDefault("SUCCEEDED", 0);
        int failed = byStatus.getOrDefault("FAILED", 0);
        int total = byStatus.values().stream().mapToInt(Integer::intValue).sum();
        int open = byStatus.getOrDefault("ISSUED", 0) + byStatus.getOrDefault("DELIVERED", 0);
        Map<String, Integer> last24h = zeroFill(COMMAND_STATUSES);
        last24h.putAll(store.commandCountsSince(edition, now.minus(Duration.ofHours(24))));
        CommandLatencies latencies = store.commandLatencies(edition);
        return new CommandSummary(
                total,
                open,
                byStatus,
                succeeded + failed,
                SupervisionMetrics.failureRatePercent(succeeded, failed),
                last24h,
                SupervisionMetrics.round3(latencies.avgDeliverySeconds()),
                SupervisionMetrics.round3(latencies.avgCompletionSeconds()),
                dailyActivity(edition, now));
    }

    private List<DailyActivity> dailyActivity(String edition, Instant now) {
        LocalDate today = LocalDate.ofInstant(now, ZoneOffset.UTC);
        LocalDate startDay = today.minusDays(DAILY_WINDOW_DAYS - 1L);
        Instant since = startDay.atStartOfDay(ZoneOffset.UTC).toInstant();
        Map<LocalDate, Integer> issued = store.commandDailyIssued(edition, since);
        Map<LocalDate, int[]> terminal = new LinkedHashMap<>();
        for (DailyTerminalRow row : store.commandDailyTerminal(edition, since)) {
            int[] counts = terminal.computeIfAbsent(row.day(), d -> new int[4]);
            int slot = switch (row.status()) {
                case "SUCCEEDED" -> 0;
                case "FAILED" -> 1;
                case "EXPIRED" -> 2;
                default -> 3;
            };
            counts[slot] += row.total();
        }
        List<DailyActivity> out = new ArrayList<>();
        for (LocalDate day = startDay; !day.isAfter(today); day = day.plusDays(1)) {
            int[] counts = terminal.getOrDefault(day, new int[4]);
            out.add(new DailyActivity(
                    day.toString(),
                    issued.getOrDefault(day, 0),
                    counts[0],
                    counts[1],
                    counts[2],
                    counts[3]));
        }
        return out;
    }

    private OperationSummary summarizeOperations(String edition, Instant now) {
        Map<String, Integer> byRisk = zeroFill(RISK_LEVELS);
        byRisk.putAll(store.operationCountsByRisk(edition));
        OperationTotals totals = store.operationTotals(edition, now.minus(Duration.ofHours(24)));
        return new OperationSummary(
                totals.total(), totals.recent(), byRisk, store.operationCountsByType(edition));
    }

    private List<SupervisionAlert> buildAlerts(List<DerivedConnection> connections, String edition, Instant now) {
        List<SupervisionAlert> alerts = new ArrayList<>();
        for (DerivedConnection c : connections) {
            if (!"ACTIVE".equals(c.row().installationStatus())) {
                continue;
            }
            String installationId = c.row().installationId().toString();
            Instant healthObservedAt =
                    c.row().telemetryReceivedAt() != null ? c.row().telemetryReceivedAt() : c.lastContactAt();
            if ("FAILING".equals(c.health())) {
                alerts.add(new SupervisionAlert(
                        "INSTALLATION_HEALTH_FAILING",
                        "CRITICAL",
                        "INSTALLATION",
                        installationId,
                        c.row().instanceName(),
                        healthObservedAt));
            } else if ("DEGRADED".equals(c.health())) {
                alerts.add(new SupervisionAlert(
                        "INSTALLATION_HEALTH_DEGRADED",
                        "WARN",
                        "INSTALLATION",
                        installationId,
                        c.row().instanceName(),
                        healthObservedAt));
            }
            if (c.state() == ConnectionStates.OFFLINE) {
                alerts.add(new SupervisionAlert(
                        "INSTALLATION_OFFLINE",
                        "CRITICAL",
                        "INSTALLATION",
                        installationId,
                        c.row().instanceName(),
                        c.lastContactAt()));
            }
        }
        Instant since = now.minus(Duration.ofHours(24));
        for (CommandAlertRow row : store.failedCommandsSince(edition, since, ALERT_LIMIT_PER_KIND)) {
            alerts.add(commandAlert("COMMAND_FAILED_24H", "WARN", row));
        }
        for (CommandAlertRow row : store.expiringCommands(
                edition, now, now.plus(expiringWindow), ALERT_LIMIT_PER_KIND)) {
            alerts.add(commandAlert("COMMAND_EXPIRING", "WARN", row));
        }
        for (CommandAlertRow row : store.expiredCommandsSince(edition, since, ALERT_LIMIT_PER_KIND)) {
            alerts.add(commandAlert("COMMAND_EXPIRED_24H", "INFO", row));
        }
        addBootstrapAlerts(alerts, edition);
        addSigningKeyAlerts(alerts);
        alerts.sort(Comparator.comparing((SupervisionAlert a) -> SupervisionMetrics.severityRank(a.severity()))
                .thenComparing(a -> a.observedAt() == null ? Instant.EPOCH : a.observedAt(), Comparator.reverseOrder())
                .thenComparing(SupervisionAlert::code)
                .thenComparing(SupervisionAlert::subjectId));
        return alerts;
    }

    private void addBootstrapAlerts(List<SupervisionAlert> alerts, String edition) {
        List<SupervisionAlert> refusing = new ArrayList<>();
        List<SupervisionAlert> stale = new ArrayList<>();
        for (FleetBootstrap row : bootstrapDiagnostics.fleet()) {
            if (!"ACTIVE".equals(row.installationStatus())) {
                continue;
            }
            if (edition != null && !edition.equals(row.edition())) {
                continue;
            }
            String installationId = row.installationId().toString();
            if (row.state() == BootstrapDiagnostics.State.REFUSED) {
                refusing.add(new SupervisionAlert(
                        "RUNTIME_BOOTSTRAP_REFUSING",
                        "WARN",
                        "INSTALLATION",
                        installationId,
                        row.instanceName(),
                        row.lastRefusalAt()));
            } else if (row.state() == BootstrapDiagnostics.State.STALE) {
                stale.add(new SupervisionAlert(
                        "RUNTIME_BOOTSTRAP_STALE",
                        "WARN",
                        "INSTALLATION",
                        installationId,
                        row.instanceName(),
                        row.lastPullAt()));
            }
        }
        alerts.addAll(limitByObservedAtDesc(refusing));
        alerts.addAll(limitByObservedAtDesc(stale));
    }

    /** Alertes plateforme (L19, CC-ADR-029) : indépendantes de l'édition, la clé de signature est globale. */
    private void addSigningKeyAlerts(List<SupervisionAlert> alerts) {
        RotationStatus status = signingKeys.rotationStatus();
        var active = status.activeKey();
        if ("EXPIRED".equals(active.state())) {
            alerts.add(new SupervisionAlert(
                    "SIGNING_KEY_EXPIRED",
                    "CRITICAL",
                    "SIGNING_KEY",
                    active.keyId(),
                    "Clé de signature active au-delà de l'âge maximal",
                    active.expiresAt()));
        } else if ("EXPIRING".equals(active.state())) {
            alerts.add(new SupervisionAlert(
                    "SIGNING_KEY_EXPIRING",
                    "WARN",
                    "SIGNING_KEY",
                    active.keyId(),
                    "Clé de signature active proche de l'âge maximal",
                    active.expiresAt().minusSeconds(status.expiryWarningWindowSeconds())));
        }
    }

    private static List<SupervisionAlert> limitByObservedAtDesc(List<SupervisionAlert> alerts) {
        return alerts.stream()
                .sorted(Comparator.comparing(
                                (SupervisionAlert a) -> a.observedAt() == null ? Instant.EPOCH : a.observedAt(),
                                Comparator.reverseOrder())
                        .thenComparing(SupervisionAlert::subjectId))
                .limit(ALERT_LIMIT_PER_KIND)
                .toList();
    }

    private static SupervisionAlert commandAlert(String code, String severity, CommandAlertRow row) {
        return new SupervisionAlert(
                code,
                severity,
                "COMMAND",
                row.id().toString(),
                row.commandType() + " · " + row.instanceName(),
                row.observedAt());
    }

    private ConnectionView toView(DerivedConnection c) {
        ConnectionRow r = c.row();
        return new ConnectionView(
                r.installationId(),
                r.instanceId(),
                r.instanceName(),
                r.customerName(),
                r.editionCode(),
                r.installationStatus(),
                c.state().name(),
                c.health(),
                c.appVersion(),
                c.clockSkewMs(),
                r.enrolledAt(),
                r.lastSeenAt(),
                c.lastContactAt(),
                c.ageSeconds(),
                r.telemetryReceivedAt(),
                r.registryReceivedAt());
    }

    private static OperationView toOperationView(OperationRow row) {
        Long durationMs = null;
        if (row.completedAt() != null && row.requestedAt() != null) {
            durationMs = Math.max(0, Duration.between(row.requestedAt(), row.completedAt()).toMillis());
        }
        return new OperationView(
                row.id(),
                row.operationType(),
                row.targetType(),
                row.targetId(),
                row.requestedBy(),
                row.requestedAt(),
                row.reason(),
                row.riskLevel(),
                row.approvalState(),
                row.executionState(),
                row.resultReference(),
                row.correlationId(),
                row.completedAt(),
                row.editionCode(),
                durationMs);
    }

    private SupervisionThresholds thresholds() {
        return new SupervisionThresholds(
                staleAfter.toSeconds(), offlineAfter.toSeconds(), expiringWindow.toSeconds());
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    private static Map<String, Integer> zeroFill(List<String> keys) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String key : keys) {
            out.put(key, 0);
        }
        return out;
    }

    private static Instant latest(Instant a, Instant b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return a.isAfter(b) ? a : b;
    }

    private static String normalizeEdition(String raw) {
        return raw == null || raw.isBlank() ? null : EditionCodes.normalize(raw);
    }

    private static String normalizeState(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        ConnectionStates state = ConnectionStates.parse(raw);
        if (state == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Unknown connection state");
        }
        return state.name();
    }

    private static String normalizeRiskLevel(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String risk = raw.trim().toUpperCase(Locale.ROOT);
        if (!RISK_LEVELS.contains(risk)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Unknown risk level");
        }
        return risk;
    }

    private static String normalizeOperationType(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String type = raw.trim().toUpperCase(Locale.ROOT);
        if (!OPERATION_TYPE_PATTERN.matcher(type).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Invalid operation type");
        }
        return type;
    }

    private static String formatCursor(Instant at, UUID id) {
        return at.toString() + "|" + id;
    }

    private static CursorKey parseCursor(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String cursor = raw.trim();
        int sep = cursor.lastIndexOf('|');
        if (sep <= 0 || sep == cursor.length() - 1) {
            throw invalidCursor();
        }
        try {
            return new CursorKey(Instant.parse(cursor.substring(0, sep)), UUID.fromString(cursor.substring(sep + 1)));
        } catch (RuntimeException e) {
            throw invalidCursor();
        }
    }

    private static ApiException invalidCursor() {
        return new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Invalid cursor");
    }

    private static boolean isAfterCursor(Instant sortAt, UUID id, CursorKey cursor) {
        int cmp = sortAt.compareTo(cursor.at());
        if (cmp < 0) {
            return true;
        }
        if (cmp > 0) {
            return false;
        }
        return id.compareTo(cursor.id()) < 0;
    }

    private record CursorKey(Instant at, UUID id) {}

    private record DerivedConnection(
            ConnectionRow row,
            ConnectionStates state,
            String health,
            String appVersion,
            Long clockSkewMs,
            Instant lastContactAt,
            Long ageSeconds,
            Instant sortAt) {}

    public record SupervisionThresholds(
            long staleAfterSeconds, long offlineAfterSeconds, long commandExpiringSeconds) {}

    public record ConnectionSummary(
            int total,
            int active,
            int revoked,
            Map<String, Integer> byState,
            Map<String, Integer> byHealth) {}

    public record DailyActivity(
            String day, int issued, int succeeded, int failed, int expired, int cancelled) {}

    public record CommandSummary(
            int total,
            int open,
            Map<String, Integer> byStatus,
            int completed,
            Double failureRatePercent,
            Map<String, Integer> last24h,
            Double averageDeliverySeconds,
            Double averageCompletionSeconds,
            List<DailyActivity> daily) {}

    public record OperationSummary(
            int total, int last24h, Map<String, Integer> byRiskLevel, Map<String, Integer> byType) {}

    public record SupervisionAlert(
            String code, String severity, String subjectType, String subjectId, String subjectLabel, Instant observedAt) {}

    public record SupervisionOverview(
            Instant generatedAt,
            String edition,
            SupervisionThresholds thresholds,
            ConnectionSummary connections,
            CommandSummary commands,
            OperationSummary operations,
            List<SupervisionAlert> alerts) {}

    public record ConnectionView(
            UUID installationId,
            UUID instanceId,
            String instanceName,
            String customerName,
            String editionCode,
            String installationStatus,
            String state,
            String health,
            String appVersion,
            Long clockSkewMs,
            Instant enrolledAt,
            Instant lastSeenAt,
            Instant lastContactAt,
            Long ageSeconds,
            Instant telemetryReceivedAt,
            Instant registryReceivedAt) {}

    public record ConnectionsPage(
            Instant generatedAt,
            String edition,
            SupervisionThresholds thresholds,
            List<ConnectionView> items,
            String nextCursor) {}

    public record OperationView(
            UUID id,
            String operationType,
            String targetType,
            String targetId,
            UUID requestedBy,
            Instant requestedAt,
            String reason,
            String riskLevel,
            String approvalState,
            String executionState,
            String resultReference,
            String correlationId,
            Instant completedAt,
            String editionCode,
            Long durationMs) {}

    public record OperationsPage(Instant generatedAt, String edition, List<OperationView> items, String nextCursor) {}
}
