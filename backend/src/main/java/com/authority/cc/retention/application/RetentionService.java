package com.authority.cc.retention.application;

import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.StepUpService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.operations.domain.Operation;
import com.authority.cc.retention.domain.RetentionPolicy;
import com.authority.cc.retention.domain.RetentionPolicy.Target;
import com.authority.cc.retention.infrastructure.persistence.RetentionStore;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.audit.AuditService.AuditEventView;
import com.authority.cc.shared.audit.AuditService.AuditFilter;
import com.authority.cc.shared.error.ApiException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Rétention d'exploitation (L20, CC-ADR-030) : purge planifiée et déclenchement manuel ADMIN des
 * données périssables, lecture seule du statut, chaque purge tracée dans l'audit. Aucune migration.
 */
@Service
public class RetentionService {

    private static final String OPERATION_TYPE = "RETENTION_PURGE";
    private static final String AUDIT_ACTION = "RETENTION_PURGED";
    private static final TypeReference<Map<String, Long>> COUNTS_TYPE = new TypeReference<>() {};

    private final RetentionStore store;
    private final AuditService audit;
    private final OperationService operations;
    private final StepUpService stepUp;
    private final ObjectMapper json;
    private final boolean enabled;
    private final long purgeIntervalSeconds;
    private final int batchSize;
    private final Map<Target, Duration> retentions;

    public RetentionService(
            RetentionStore store,
            AuditService audit,
            OperationService operations,
            StepUpService stepUp,
            ObjectMapper json,
            @Value("${cc.retention.enabled:true}") boolean enabled,
            @Value("${cc.retention.purge-interval-ms:3600000}") long purgeIntervalMs,
            @Value("${cc.retention.batch-size:10000}") int batchSize,
            @Value("${cc.retention.login-attempt:P30D}") Duration loginAttempt,
            @Value("${cc.retention.session:P30D}") Duration session,
            @Value("${cc.retention.oidc:P30D}") Duration oidc,
            @Value("${cc.retention.alert-delivery:P90D}") Duration alertDelivery) {
        this.store = store;
        this.audit = audit;
        this.operations = operations;
        this.stepUp = stepUp;
        this.json = json;
        this.enabled = enabled;
        this.purgeIntervalSeconds = purgeIntervalMs / 1000;
        this.batchSize = batchSize;
        Map<Target, Duration> map = new EnumMap<>(Target.class);
        map.put(Target.LOGIN_ATTEMPT, loginAttempt);
        map.put(Target.OPERATOR_SESSION, session);
        map.put(Target.PORTAL_SESSION, session);
        map.put(Target.OIDC_AUTH_CODE, oidc);
        map.put(Target.OIDC_REFRESH_TOKEN, oidc);
        map.put(Target.ALERT_DELIVERY, alertDelivery);
        this.retentions = map;
    }

    @Transactional(readOnly = true)
    public RetentionStatus status(OperatorPrincipal principal) {
        OperatorGuard.requireAdmin(principal);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        List<TargetStatus> targets = new ArrayList<>();
        for (Target target : Target.values()) {
            Duration retention = retentions.get(target);
            long eligible = store.countEligible(target, RetentionPolicy.cutoff(now, retention));
            targets.add(new TargetStatus(target.key(), target.table(), retention.toSeconds(), eligible));
        }
        LastRun lastRun = audit.list(null, 1, new AuditFilter(null, null, AUDIT_ACTION)).stream()
                .findFirst()
                .map(event -> new LastRun(
                        event.occurredAt(), event.actorType(), event.actorId(), event.metadata()))
                .orElse(null);
        return new RetentionStatus(now, enabled, purgeIntervalSeconds, batchSize, targets, lastRun);
    }

    @Transactional
    public PurgeResult purge(
            OperatorPrincipal principal, String reason, String stepUpCode, String idempotencyKey) {
        OperatorGuard.requireAdmin(principal);
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.IDEMPOTENCY_REQUIRED", "Idempotency-Key header is required");
        }
        var existing = operations.findByIdempotencyKey(idempotencyKey.trim());
        if (existing.isPresent()) {
            Operation operation = existing.get();
            if (!OPERATION_TYPE.equals(operation.operationType())) {
                throw new ApiException(
                        HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotency key already used for another operation");
            }
            Map<String, Long> counts = readCounts(operation.payloadSummary());
            return new PurgeResult(operation.completedAt(), counts, RetentionPolicy.total(counts));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Map<String, Long> counts = executePurge(now);
        long total = RetentionPolicy.total(counts);
        Operation operation = operations.record(
                OPERATION_TYPE, "RETENTION", "platform", principal.operatorId(), reason,
                "L2", idempotencyKey.trim(), "retention:platform");
        operations.annotatePayloadSummary(operation.id(), json.writeValueAsString(counts));
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("operationId", operation.id().toString());
        counts.forEach((key, value) -> metadata.put(key, String.valueOf(value)));
        metadata.put("total", String.valueOf(total));
        audit.append(
                "OPERATOR", principal.operatorId().toString(), AUDIT_ACTION, "RETENTION", "platform", metadata);
        return new PurgeResult(now, counts, total);
    }

    /** Purge planifiée : audit SYSTEM uniquement si au moins une ligne a été supprimée. */
    @Transactional
    public void purgeScheduled() {
        if (!enabled) {
            return;
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Map<String, Long> counts = executePurge(now);
        long total = RetentionPolicy.total(counts);
        if (total == 0) {
            return;
        }
        Map<String, String> metadata = new LinkedHashMap<>();
        counts.forEach((key, value) -> metadata.put(key, String.valueOf(value)));
        metadata.put("total", String.valueOf(total));
        audit.append("SYSTEM", "retention-scheduler", AUDIT_ACTION, "RETENTION", "platform", metadata);
    }

    private Map<String, Long> executePurge(Instant now) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (Target target : Target.values()) {
            Instant cutoff = RetentionPolicy.cutoff(now, retentions.get(target));
            counts.put(target.key(), (long) store.deleteBatch(target, cutoff, batchSize));
        }
        return counts;
    }

    private Map<String, Long> readCounts(String payloadSummary) {
        if (payloadSummary == null || payloadSummary.isBlank()) {
            return new LinkedHashMap<>();
        }
        return json.readValue(payloadSummary, COUNTS_TYPE);
    }

    public record TargetStatus(String key, String table, long retentionSeconds, long eligibleRows) {}

    public record LastRun(
            Instant occurredAt, String actorType, String actorId, Map<String, Object> metadata) {}

    public record RetentionStatus(
            Instant generatedAt,
            boolean enabled,
            long purgeIntervalSeconds,
            int batchSize,
            List<TargetStatus> targets,
            LastRun lastRun) {}

    public record PurgeResult(Instant purgedAt, Map<String, Long> counts, long total) {}
}