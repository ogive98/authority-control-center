package com.authority.cc.agent.application;

import com.authority.cc.agent.domain.TelemetryFreshness;
import com.authority.cc.agent.domain.TelemetryPayloads;
import com.authority.cc.agent.domain.TelemetrySnapshot;
import com.authority.cc.agent.infrastructure.persistence.TelemetryStore;
import com.authority.cc.instances.application.InstanceService;
import com.authority.cc.instances.domain.Installation;
import com.authority.cc.instances.domain.ManagedInstance;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.crypto.CanonicalJson;
import com.authority.cc.shared.error.ApiException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Service
public class TelemetryService {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final TelemetryStore store;
    private final InstanceService instances;
    private final AuditService audit;
    private final ObjectMapper json;
    private final Duration clockSkew;
    private final Duration staleAfter;
    private final Duration offlineAfter;

    public TelemetryService(
            TelemetryStore store,
            InstanceService instances,
            AuditService audit,
            ObjectMapper json,
            @Value("${cc.security.agent-clock-skew:PT5M}") Duration clockSkew,
            @Value("${cc.telemetry.stale-after:PT2M}") Duration staleAfter,
            @Value("${cc.telemetry.offline-after:PT5M}") Duration offlineAfter) {
        this.store = store;
        this.instances = instances;
        this.audit = audit;
        this.json = json;
        this.clockSkew = clockSkew;
        this.staleAfter = staleAfter;
        this.offlineAfter = offlineAfter;
    }

    @Transactional
    public TelemetryResult record(Installation installation, byte[] rawBody) {
        Map<String, Object> raw;
        try {
            raw = json.readValue(rawBody == null ? new byte[0] : rawBody, MAP_TYPE);
        } catch (Exception e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Malformed telemetry body");
        }
        Instant now = Instant.now();
        TelemetryPayloads.Telemetry telemetry;
        try {
            telemetry = TelemetryPayloads.validate(raw, now, clockSkew);
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", e.getMessage());
        }
        Instant receivedAt = now.truncatedTo(ChronoUnit.MICROS);
        store.upsert(
                installation.id(),
                installation.instanceId(),
                telemetry.appVersion(),
                telemetry.health(),
                CanonicalJson.of(telemetry.components()),
                CanonicalJson.of(telemetry.metrics()),
                telemetry.collectedAt(),
                receivedAt,
                telemetry.clockSkewMs());
        store.touchInstallation(
                installation.id(), telemetry.appVersion(), telemetry.health(), telemetry.clockSkewMs(), receivedAt);
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("health", telemetry.health());
        metadata.put("components", Integer.toString(telemetry.components().size()));
        metadata.put("metrics", Integer.toString(telemetry.metrics().size()));
        audit.append(
                "AGENT",
                installation.id().toString(),
                "TELEMETRY_RECEIVED",
                "INSTALLATION",
                installation.id().toString(),
                metadata);
        return new TelemetryResult("RECORDED", receivedAt, telemetry.health());
    }

    public InstanceTelemetryView telemetryOfInstance(UUID instanceId) {
        ManagedInstance instance = instances.require(instanceId);
        Instant now = Instant.now();
        Map<String, TelemetrySnapshot> snapshots = store.mapByInstallation(instance.id());
        List<InstallationTelemetry> rows = new ArrayList<>();
        for (Installation installation : instances.installationsOf(instance.id())) {
            TelemetrySnapshot snapshot = snapshots.get(installation.id().toString());
            Instant lastContact = latest(installation.lastSeenAt(), snapshot == null ? null : snapshot.receivedAt());
            TelemetryFreshness freshness = TelemetryFreshness.derive(lastContact, now, staleAfter, offlineAfter);
            Long ageSeconds = lastContact == null ? null : Math.max(0, Duration.between(lastContact, now).getSeconds());
            rows.add(new InstallationTelemetry(
                    installation.id(),
                    installation.status(),
                    installation.lastSeenAt(),
                    installation.lastHealth(),
                    freshness.name(),
                    lastContact,
                    ageSeconds,
                    snapshot));
        }
        return new InstanceTelemetryView(
                instance.id(), staleAfter.toSeconds(), offlineAfter.toSeconds(), now, rows);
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

    public record TelemetryResult(String status, Instant receivedAt, String health) {}

    public record InstallationTelemetry(
            UUID installationId,
            String installationStatus,
            Instant lastSeenAt,
            String lastHealth,
            String freshness,
            Instant lastContactAt,
            Long ageSeconds,
            TelemetrySnapshot telemetry) {}

    public record InstanceTelemetryView(
            UUID instanceId,
            long staleAfterSeconds,
            long offlineAfterSeconds,
            Instant generatedAt,
            List<InstallationTelemetry> installations) {}
}
