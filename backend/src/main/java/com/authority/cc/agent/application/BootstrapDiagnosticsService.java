package com.authority.cc.agent.application;

import com.authority.cc.agent.domain.BootstrapDiagnostics;
import com.authority.cc.agent.infrastructure.persistence.BootstrapDiagnosticsStore;
import com.authority.cc.agent.infrastructure.persistence.BootstrapDiagnosticsStore.Counts;
import com.authority.cc.agent.infrastructure.persistence.BootstrapDiagnosticsStore.EventRow;
import com.authority.cc.agent.infrastructure.persistence.BootstrapDiagnosticsStore.FleetRow;
import com.authority.cc.instances.application.InstanceService;
import com.authority.cc.instances.domain.Installation;
import com.authority.cc.instances.domain.ManagedInstance;
import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.error.ApiException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Diagnostics de flotte du démarrage runtime, dérivés du journal d'audit en lecture seule (L18, CC-ADR-028). */
@Service
public class BootstrapDiagnosticsService {

    private static final List<String> PULL_ACTIONS = List.of("RUNTIME_BOOTSTRAP_PULLED");
    private static final List<String> REFUSAL_ACTIONS =
            List.of("RUNTIME_BOOTSTRAP_REFUSED", "INSTALLATION_AUTH_REJECTED");
    private static final List<String> ALL_ACTIONS = List.of(
            "RUNTIME_BOOTSTRAP_PULLED", "RUNTIME_BOOTSTRAP_REFUSED", "INSTALLATION_AUTH_REJECTED");
    private static final int RECENT_LIMIT = 20;

    private final InstanceService instances;
    private final BootstrapDiagnosticsStore store;
    private final Duration staleAfter;

    public BootstrapDiagnosticsService(
            InstanceService instances,
            BootstrapDiagnosticsStore store,
            @Value("${cc.runtime.bootstrap-diagnostics-stale-after:PT24H}") Duration staleAfter) {
        this.instances = instances;
        this.store = store;
        this.staleAfter = staleAfter;
    }

    @Transactional(readOnly = true)
    public DiagnosticsView diagnostics(UUID installationId) {
        Installation installation = instances.findInstallation(installationId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Installation not found"));
        ManagedInstance instance = instances.find(installation.instanceId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Instance not found"));
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        EventRow lastPull = store.lastEvent(installationId, PULL_ACTIONS).orElse(null);
        EventRow lastRefusal = store.lastEvent(installationId, REFUSAL_ACTIONS).orElse(null);
        BootstrapDiagnostics.State state = BootstrapDiagnostics.state(
                installation.status(),
                lastPull == null ? null : lastPull.sequence(),
                lastPull == null ? null : lastPull.occurredAt(),
                lastRefusal == null ? null : lastRefusal.sequence(),
                lastRefusal == null ? null : lastRefusal.occurredAt(),
                now,
                staleAfter);
        Counts counts = store.counts(installationId, now.minus(Duration.ofHours(24)));
        List<EventView> recentEvents = store.recentEvents(installationId, ALL_ACTIONS, RECENT_LIMIT).stream()
                .map(event -> new EventView(
                        event.sequence(), event.occurredAt(), event.action(), event.metadata(), event.correlationId()))
                .toList();
        Instant offlineCacheUntil = lastPull == null ? null : instantOf(lastPull.metadata(), "offlineCacheUntil");
        return new DiagnosticsView(
                now,
                new InstallationDiagnostics(
                        installation.id(),
                        installation.instanceId(),
                        instance.name(),
                        instance.editionCode(),
                        instance.environment(),
                        installation.status(),
                        Ed25519Keys.fingerprint(installation.publicKey()),
                        installation.hostname(),
                        installation.appVersion(),
                        installation.platform(),
                        installation.enrolledAt(),
                        installation.lastSeenAt(),
                        installation.lastHealth(),
                        installation.revokedAt(),
                        installation.revokedReason()),
                state,
                staleAfter.toSeconds(),
                lastPull == null ? null : pullView(lastPull),
                lastRefusal == null ? null : refusalView(lastRefusal),
                offlineCacheUntil,
                offlineCacheUntil != null && offlineCacheUntil.isAfter(now),
                new CountsView(
                        counts.pulledTotal(),
                        counts.refusedTotal(),
                        counts.authRejectedTotal(),
                        counts.pulled24h(),
                        counts.refused24h()),
                recentEvents);
    }

    @Transactional(readOnly = true)
    public List<FleetBootstrap> fleet() {
        Instant now = Instant.now();
        return store.fleetRows().stream()
                .map(row -> toFleet(row, now))
                .toList();
    }

    public long staleAfterSeconds() {
        return staleAfter.toSeconds();
    }

    private FleetBootstrap toFleet(FleetRow row, Instant now) {
        BootstrapDiagnostics.State state = BootstrapDiagnostics.state(
                row.installationStatus(),
                row.lastPullSequence(),
                row.lastPullAt(),
                row.lastRefusalSequence(),
                row.lastRefusalAt(),
                now,
                staleAfter);
        return new FleetBootstrap(
                row.installationId(),
                row.instanceId(),
                row.instanceName(),
                row.editionCode(),
                row.installationStatus(),
                state,
                row.lastPullAt(),
                row.lastRefusalAt());
    }

    private static PullView pullView(EventRow event) {
        Map<String, Object> metadata = event.metadata();
        return new PullView(
                event.sequence(),
                event.occurredAt(),
                stringOf(metadata, "licenseState"),
                stringOf(metadata, "entitlementState"),
                stringOf(metadata, "edition"),
                stringOf(metadata, "keyId"),
                instantOf(metadata, "offlineCacheUntil"),
                event.correlationId());
    }

    private static RefusalView refusalView(EventRow event) {
        return new RefusalView(
                event.sequence(),
                event.occurredAt(),
                event.action(),
                stringOf(event.metadata(), "reason"),
                event.correlationId());
    }

    private static String stringOf(Map<String, Object> metadata, String key) {
        Object value = metadata == null ? null : metadata.get(key);
        return value == null ? null : value.toString();
    }

    private static Instant instantOf(Map<String, Object> metadata, String key) {
        String value = stringOf(metadata, key);
        if (value == null) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (RuntimeException e) {
            return null;
        }
    }

    public record FleetBootstrap(
            UUID installationId,
            UUID instanceId,
            String instanceName,
            String edition,
            String installationStatus,
            BootstrapDiagnostics.State state,
            Instant lastPullAt,
            Instant lastRefusalAt) {}

    public record DiagnosticsView(
            Instant generatedAt,
            InstallationDiagnostics installation,
            BootstrapDiagnostics.State state,
            long staleAfterSeconds,
            PullView lastPull,
            RefusalView lastRefusal,
            Instant offlineCacheUntil,
            boolean offlineCacheActive,
            CountsView counts,
            List<EventView> recentEvents) {}

    public record InstallationDiagnostics(
            UUID id,
            UUID instanceId,
            String instanceName,
            String edition,
            String environment,
            String status,
            String keyFingerprint,
            String hostname,
            String appVersion,
            String platform,
            Instant enrolledAt,
            Instant lastSeenAt,
            String lastHealth,
            Instant revokedAt,
            String revokedReason) {}

    public record PullView(
            long sequence,
            Instant occurredAt,
            String licenseState,
            String entitlementState,
            String edition,
            String keyId,
            Instant offlineCacheUntil,
            String correlationId) {}

    public record RefusalView(
            long sequence, Instant occurredAt, String action, String reason, String correlationId) {}

    public record CountsView(
            long pulledTotal, long refusedTotal, long authRejectedTotal, long pulled24h, long refused24h) {}

    public record EventView(
            long sequence, Instant occurredAt, String action, Map<String, Object> metadata, String correlationId) {}
}
