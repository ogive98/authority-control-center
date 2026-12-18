package com.authority.cc.registry.application;

import com.authority.cc.editions.domain.EditionCodes;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.StepUpService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.instances.application.InstanceService;
import com.authority.cc.instances.domain.Installation;
import com.authority.cc.instances.domain.ManagedInstance;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.registry.domain.ComponentGovernance;
import com.authority.cc.registry.domain.RegistryPayloads;
import com.authority.cc.registry.infrastructure.persistence.RegistryStore;
import com.authority.cc.registry.infrastructure.persistence.RegistryStore.AggregateRow;
import com.authority.cc.registry.infrastructure.persistence.RegistryStore.GovernanceRecord;
import com.authority.cc.registry.infrastructure.persistence.RegistryStore.Snapshot;
import com.authority.cc.shared.audit.AuditService;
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
public class RegistryService {

    private static final String OP_LIFECYCLE = "COMPONENT_LIFECYCLE_SET";
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final RegistryStore store;
    private final InstanceService instances;
    private final StepUpService stepUp;
    private final OperationService operations;
    private final AuditService audit;
    private final ObjectMapper json;
    private final Duration clockSkew;

    public RegistryService(
            RegistryStore store,
            InstanceService instances,
            StepUpService stepUp,
            OperationService operations,
            AuditService audit,
            ObjectMapper json,
            @Value("${cc.security.agent-clock-skew:PT5M}") Duration clockSkew) {
        this.store = store;
        this.instances = instances;
        this.stepUp = stepUp;
        this.operations = operations;
        this.audit = audit;
        this.json = json;
        this.clockSkew = clockSkew;
    }

    @Transactional
    public DeclarationResult record(Installation installation, byte[] rawBody) {
        Map<String, Object> raw;
        try {
            raw = json.readValue(rawBody == null ? new byte[0] : rawBody, MAP_TYPE);
        } catch (Exception e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Malformed registry body");
        }
        Instant now = Instant.now();
        RegistryPayloads.Declaration declaration;
        try {
            declaration = RegistryPayloads.validate(raw, now, clockSkew);
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", e.getMessage());
        }
        Instant receivedAt = now.truncatedTo(ChronoUnit.MICROS);
        store.replaceSnapshot(
                installation.id(),
                installation.instanceId(),
                declaration.collectedAt().truncatedTo(ChronoUnit.MICROS),
                receivedAt,
                declaration.components());
        audit.append(
                "AGENT",
                installation.id().toString(),
                "REGISTRY_DECLARED",
                "INSTALLATION",
                installation.id().toString(),
                Map.of("components", Integer.toString(declaration.components().size())));
        return new DeclarationResult("RECORDED", receivedAt, declaration.components().size());
    }

    public ComponentsView components(String rawEdition, UUID instanceId, String rawCursor, int limit) {
        String edition = normalizeEdition(rawEdition);
        String cursor = normalizeCursor(rawCursor);
        int bounded = Math.max(1, Math.min(limit, 100));
        List<String> keys = store.aggregatedKeys(edition, instanceId, cursor, bounded + 1);
        boolean hasMore = keys.size() > bounded;
        List<String> page = hasMore ? keys.subList(0, bounded) : keys;
        Map<String, GovernanceRecord> governance = store.allGovernance();
        Map<String, ComponentSummary> grouped = new LinkedHashMap<>();
        for (String key : page) {
            grouped.put(key, new ComponentSummary(key, null, null, 0, null, new ArrayList<>()));
        }
        for (AggregateRow row : store.aggregate(edition, instanceId, page)) {
            ComponentSummary summary = grouped.get(row.key());
            GovernanceRecord gov = governance.get(row.key());
            summary.versions().add(new VersionCount(row.version(), row.installations()));
            grouped.put(
                    row.key(),
                    new ComponentSummary(
                            row.key(),
                            gov == null ? null : gov.lifecycle(),
                            gov == null ? null : gov.note(),
                            summary.installationCount() + row.installations(),
                            latest(summary.lastReceivedAt(), row.lastReceivedAt()),
                            summary.versions()));
        }
        List<ComponentSummary> items = new ArrayList<>(grouped.values());
        String next = hasMore ? page.get(page.size() - 1) : null;
        return new ComponentsView(Instant.now().truncatedTo(ChronoUnit.MICROS), items, next);
    }

    public InstanceRegistryView instanceRegistry(UUID instanceId) {
        ManagedInstance instance = instances.require(instanceId);
        Map<String, Snapshot> snapshots = store.snapshotsByInstance(instance.id());
        Map<String, GovernanceRecord> governance = store.allGovernance();
        List<InstallationRegistryView> rows = new ArrayList<>();
        for (Installation installation : instances.installationsOf(instance.id())) {
            Snapshot snapshot = snapshots.get(installation.id().toString());
            List<ComponentView> components = new ArrayList<>();
            if (snapshot != null) {
                for (RegistryPayloads.Component component : snapshot.components()) {
                    GovernanceRecord gov = governance.get(component.key());
                    components.add(new ComponentView(
                            component.key(),
                            component.version(),
                            gov == null ? null : gov.lifecycle(),
                            gov == null ? null : gov.note()));
                }
            }
            rows.add(new InstallationRegistryView(
                    installation.id(),
                    installation.status(),
                    snapshot != null,
                    snapshot == null ? null : snapshot.collectedAt(),
                    snapshot == null ? null : snapshot.receivedAt(),
                    components));
        }
        return new InstanceRegistryView(
                instance.id(), Instant.now().truncatedTo(ChronoUnit.MICROS), rows);
    }

    @Transactional
    public ComponentGovernanceView setLifecycle(
            OperatorPrincipal principal,
            String rawKey,
            String rawLifecycle,
            String rawNote,
            String reason,
            String stepUpCode) {
        OperatorGuard.requireWrite(principal);
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String key;
        String lifecycle;
        String note;
        try {
            key = ComponentGovernance.requireKey(rawKey);
            lifecycle = ComponentGovernance.normalizeLifecycle(rawLifecycle);
            note = ComponentGovernance.normalizeNote(rawNote);
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", e.getMessage());
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        store.upsertGovernance(key, lifecycle, note, now, principal.operatorId());
        var operation = operations.record(
                OP_LIFECYCLE,
                "COMPONENT",
                key,
                principal.operatorId(),
                reason.trim(),
                "L1",
                null,
                "component:" + key);
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("operationId", operation.id().toString());
        metadata.put("lifecycle", lifecycle);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "COMPONENT_LIFECYCLE_CHANGED",
                "COMPONENT",
                key,
                metadata);
        return new ComponentGovernanceView(key, lifecycle, note, now, principal.operatorId());
    }

    private static String normalizeEdition(String raw) {
        return raw == null || raw.isBlank() ? null : EditionCodes.normalize(raw);
    }

    private static String normalizeCursor(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String cursor = raw.trim();
        if (!RegistryPayloads.KEY_PATTERN.matcher(cursor).matches()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Invalid registry cursor");
        }
        return cursor;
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

    public record DeclarationResult(String status, Instant receivedAt, int components) {}

    public record VersionCount(String version, int installations) {}

    public record ComponentSummary(
            String key,
            String lifecycle,
            String note,
            int installationCount,
            Instant lastReceivedAt,
            List<VersionCount> versions) {}

    public record ComponentsView(Instant generatedAt, List<ComponentSummary> items, String nextCursor) {}

    public record ComponentView(String key, String version, String lifecycle, String note) {}

    public record InstallationRegistryView(
            UUID installationId,
            String installationStatus,
            boolean declared,
            Instant collectedAt,
            Instant receivedAt,
            List<ComponentView> components) {}

    public record InstanceRegistryView(
            UUID instanceId, Instant generatedAt, List<InstallationRegistryView> installations) {}

    public record ComponentGovernanceView(
            String key, String lifecycle, String note, Instant updatedAt, UUID updatedBy) {}
}
