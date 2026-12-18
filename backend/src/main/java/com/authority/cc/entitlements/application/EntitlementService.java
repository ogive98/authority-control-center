package com.authority.cc.entitlements.application;

import com.authority.cc.customers.application.CustomerService;
import com.authority.cc.customers.domain.PlatformCustomer;
import com.authority.cc.editions.domain.EditionCodes;
import com.authority.cc.entitlements.domain.EntitlementAssignment;
import com.authority.cc.entitlements.domain.EntitlementDocuments;
import com.authority.cc.entitlements.domain.EntitlementState;
import com.authority.cc.entitlements.domain.Entitlements;
import com.authority.cc.entitlements.infrastructure.persistence.EntitlementStore;
import com.authority.cc.entitlements.infrastructure.persistence.EntitlementStore.EventRecord;
import com.authority.cc.identity.application.OperatorGuard;import com.authority.cc.identity.application.StepUpService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.instances.application.InstanceService;
import com.authority.cc.instances.domain.ManagedInstance;
import com.authority.cc.licensing.application.SigningKeyService;
import com.authority.cc.licensing.infrastructure.persistence.SigningKeyStore.SigningKeyRecord;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.crypto.CanonicalJson;
import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.error.ApiException;
import java.security.PrivateKey;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EntitlementService {

    private static final String OP_ASSIGN = "ENTITLEMENT_ASSIGN";
    private static final String OP_REVOKE = "ENTITLEMENT_REVOKE";
    private static final String REF_PREFIX = "entitlement:";

    private final EntitlementStore store;
    private final InstanceService instances;
    private final CustomerService customers;
    private final SigningKeyService signingKeys;
    private final StepUpService stepUp;
    private final OperationService operations;
    private final AuditService audit;

    public EntitlementService(
            EntitlementStore store,
            InstanceService instances,
            CustomerService customers,
            SigningKeyService signingKeys,
            StepUpService stepUp,
            OperationService operations,
            AuditService audit) {
        this.store = store;
        this.instances = instances;
        this.customers = customers;
        this.signingKeys = signingKeys;
        this.stepUp = stepUp;
        this.operations = operations;
        this.audit = audit;
    }

    @Transactional
    public EntitlementAssignment assign(
            OperatorPrincipal principal,
            UUID instanceId,
            List<String> rawModules,
            Map<String, Long> rawLimits,
            Instant effectiveFrom,
            Instant expiresAt,
            String reason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<EntitlementAssignment> replay = replayAssign(key);
        if (replay.isPresent()) {
            return replay.get();
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        if (instanceId == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "instanceId is required");
        }
        List<String> modules;
        Map<String, Long> limits;
        try {
            modules = Entitlements.normalizeModules(rawModules);
            limits = Entitlements.normalizeLimits(rawLimits);
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", e.getMessage());
        }
        if (modules.isEmpty() && limits.isEmpty()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "At least one module or limit is required");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant from = effectiveFrom == null ? now : effectiveFrom.truncatedTo(ChronoUnit.MICROS);
        if (from.isBefore(now)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "effectiveFrom must not be in the past");
        }
        if (expiresAt == null || !expiresAt.isAfter(now) || !expiresAt.isAfter(from)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "expiresAt must be after effectiveFrom");
        }
        ManagedInstance instance = instances.require(instanceId);
        if ("REVOKED".equals(instance.status()) || "DISABLED".equals(instance.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Instance is not active");
        }
        PlatformCustomer customer = customers.require(instance.customerId());
        if (!"ACTIVE".equals(customer.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Customer is not active");
        }
        int version = store.nextVersion(instanceId);
        UUID assignmentId = UUID.randomUUID();
        Optional<EntitlementAssignment> previous = store.findAssignedByInstance(instanceId);
        previous.ifPresent(prev -> {
            if (store.revoke(prev.id(), now, "Remplacée par l'affectation v" + version) != 1) {
                throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Concurrent entitlement update");
            }
            store.insertEvent(
                    prev.id(),
                    "SUPERSEDED",
                    principal.operatorId().toString(),
                    now,
                    "{\"supersededBy\":\"" + assignmentId + "\",\"assignmentVersion\":" + version + "}");
        });
        SigningKeyRecord signingKey = signingKeys.current();
        Map<String, Object> payload = EntitlementDocuments.payload(
                assignmentId,
                customer.id(),
                instanceId,
                modules,
                limits,
                from,
                expiresAt,
                version);
        PrivateKey privateKey = Ed25519Keys.decodePrivateKey(signingKey.privateKey());
        EntitlementDocuments.Signed signed = EntitlementDocuments.sign(payload, signingKey.keyId(), privateKey);
        EntitlementAssignment assignment = new EntitlementAssignment(
                assignmentId,
                customer.id(),
                instanceId,
                instance.editionCode(),
                "ASSIGNED",
                from,
                expiresAt,
                version,
                signingKey.keyId(),
                modules,
                limits,
                signed.document(),
                signed.documentHash(),
                principal.operatorId(),
                now,
                null,
                null);
        store.insert(assignment, CanonicalJson.of(signed.document()));
        store.insertEvent(assignmentId, "ASSIGNED", principal.operatorId().toString(), now, "{}");
        var operation = operations.record(
                OP_ASSIGN, "ENTITLEMENT", assignmentId.toString(), principal.operatorId(), reason, "L2", key,
                REF_PREFIX + assignmentId);
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("operationId", operation.id().toString());
        metadata.put("instanceId", instanceId.toString());
        metadata.put("edition", instance.editionCode());
        metadata.put("assignmentVersion", Integer.toString(version));
        previous.ifPresent(prev -> metadata.put("supersededAssignmentId", prev.id().toString()));
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "ENTITLEMENT_ASSIGNED",
                "ENTITLEMENT",
                assignmentId.toString(),
                metadata);
        return assignment;
    }

    @Transactional
    public EntitlementAssignment revoke(
            OperatorPrincipal principal,
            UUID assignmentId,
            String reason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<EntitlementAssignment> replay = replayRevoke(key);
        if (replay.isPresent()) {
            return replay.get();
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        EntitlementAssignment assignment = require(assignmentId);
        if (assignment.isRevoked()) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Entitlement is already revoked");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        if (store.revoke(assignmentId, now, reason) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Entitlement is already revoked");
        }
        store.insertEvent(assignmentId, "REVOKED", principal.operatorId().toString(), now, "{}");
        var operation = operations.record(
                OP_REVOKE, "ENTITLEMENT", assignmentId.toString(), principal.operatorId(), reason, "L2", key,
                REF_PREFIX + assignmentId);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "ENTITLEMENT_REVOKED",
                "ENTITLEMENT",
                assignmentId.toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "instanceId", assignment.instanceId().toString(),
                        "edition", assignment.editionCode(),
                        "assignmentVersion", Integer.toString(assignment.assignmentVersion())));
        return require(assignmentId);
    }

    public List<EntitlementAssignment> list(Instant before, int limit, String editionCode, UUID instanceId) {
        String normalized = editionCode == null || editionCode.isBlank() ? null : EditionCodes.normalize(editionCode);
        return store.list(before, limit, normalized, instanceId);
    }

    public EntitlementAssignment require(UUID id) {
        return store.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Entitlement not found"));
    }

    public List<EntitlementEvent> eventsOf(UUID assignmentId) {
        return store.listEvents(assignmentId).stream().map(EntitlementService::toEvent).toList();
    }

    private static EntitlementEvent toEvent(EventRecord e) {
        return new EntitlementEvent(e.id(), e.type(), e.actorId(), e.occurredAt(), e.metadata());
    }

    public EntitlementState stateOf(EntitlementAssignment assignment) {
        return assignment.stateAt(Instant.now());
    }

    public CurrentEntitlement currentForInstance(UUID instanceId) {
        Optional<EntitlementAssignment> assigned = store.findAssignedByInstance(instanceId);
        Instant now = Instant.now();
        EntitlementState state = assigned.map(a -> a.stateAt(now)).orElse(EntitlementState.NONE);
        Map<String, Object> document = state.servesDocument() ? assigned.get().document() : null;
        UUID assignmentId = assigned.map(EntitlementAssignment::id).orElse(null);
        return new CurrentEntitlement(state, assignmentId, document);
    }

    private String requireIdempotencyKey(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.IDEMPOTENCY_REQUIRED", "Idempotency-Key header is required");
        }
        String key = raw.trim();
        if (key.length() > 200) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Idempotency-Key is too long");
        }
        return key;
    }

    private Optional<EntitlementAssignment> replayAssign(String key) {
        return replay(key, OP_ASSIGN);
    }

    private Optional<EntitlementAssignment> replayRevoke(String key) {
        return replay(key, OP_REVOKE);
    }

    private Optional<EntitlementAssignment> replay(String key, String expectedType) {
        var existing = operations.findByIdempotencyKey(key);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        if (!expectedType.equals(existing.get().operationType())) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotency key already used for another operation");
        }
        String reference = existing.get().resultReference();
        if (reference == null || !reference.startsWith(REF_PREFIX)) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotent operation result is unavailable");
        }
        return Optional.of(require(UUID.fromString(reference.substring(REF_PREFIX.length()))));
    }

    public record CurrentEntitlement(EntitlementState state, UUID assignmentId, Map<String, Object> document) {}

    public record EntitlementEvent(
            long id, String type, String actorId, Instant occurredAt, Map<String, Object> metadata) {}
}
