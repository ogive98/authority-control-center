package com.authority.cc.licensing.application;

import com.authority.cc.customers.application.CustomerService;
import com.authority.cc.customers.domain.PlatformCustomer;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.StepUpService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.instances.application.InstanceService;
import com.authority.cc.instances.domain.ManagedInstance;
import com.authority.cc.licensing.domain.License;
import com.authority.cc.licensing.domain.LicenseDocuments;
import com.authority.cc.licensing.domain.LicenseState;
import com.authority.cc.licensing.infrastructure.persistence.LicenseStore;
import com.authority.cc.licensing.infrastructure.persistence.SigningKeyStore.SigningKeyRecord;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.crypto.CanonicalJson;
import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.error.ApiException;
import java.security.PrivateKey;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LicenseService {

    private static final String OP_ISSUE = "LICENSE_ISSUE";
    private static final String OP_REVOKE = "LICENSE_REVOKE";

    private final LicenseStore store;
    private final InstanceService instances;
    private final CustomerService customers;
    private final SigningKeyService signingKeys;
    private final StepUpService stepUp;
    private final OperationService operations;
    private final AuditService audit;

    public LicenseService(
            LicenseStore store,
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
    public License issue(
            OperatorPrincipal principal,
            UUID instanceId,
            String plan,
            Instant expiresAt,
            int graceDays,
            String reason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<License> replay = replayIssue(key);
        if (replay.isPresent()) {
            return replay.get();
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        if (plan == null || plan.isBlank() || plan.trim().length() > 60) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Invalid plan");
        }
        if (graceDays < 0 || graceDays > 365) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Invalid graceDays");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        if (expiresAt == null || !expiresAt.isAfter(now)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "expiresAt must be in the future");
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
        UUID licenseId = UUID.randomUUID();
        SigningKeyRecord signingKey = signingKeys.current();
        Map<String, Object> payload = LicenseDocuments.payload(
                licenseId,
                customer.id(),
                customer.name(),
                instance.editionCode(),
                plan.trim(),
                now,
                expiresAt,
                graceDays,
                version);
        PrivateKey privateKey = Ed25519Keys.decodePrivateKey(signingKey.privateKey());
        LicenseDocuments.Signed signed = LicenseDocuments.sign(payload, signingKey.keyId(), privateKey);
        License license = new License(
                licenseId,
                customer.id(),
                instanceId,
                instance.editionCode(),
                plan.trim(),
                "ISSUED",
                now,
                expiresAt,
                graceDays,
                version,
                signingKey.keyId(),
                signed.document(),
                signed.documentHash(),
                principal.operatorId(),
                null,
                null);
        store.insert(license, CanonicalJson.of(signed.document()));
        store.insertEvent(licenseId, "ISSUED", principal.operatorId().toString(), now, "{}");
        var operation = operations.record(
                OP_ISSUE, "LICENSE", licenseId.toString(), principal.operatorId(), reason, "L2", key,
                "license:" + licenseId);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "LICENSE_ISSUED",
                "LICENSE",
                licenseId.toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "instanceId", instanceId.toString(),
                        "edition", instance.editionCode(),
                        "licenseVersion", Integer.toString(version)));
        return license;
    }

    @Transactional
    public License issueForActor(
            UUID actorId,
            String actorType,
            UUID instanceId,
            String plan,
            Instant expiresAt,
            int graceDays,
            String reason,
            String idempotencyKey) {
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<License> replay = replayIssue(key);
        if (replay.isPresent()) {
            return replay.get();
        }
        if (plan == null || plan.isBlank() || plan.trim().length() > 60) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Invalid plan");
        }
        if (graceDays < 0 || graceDays > 365) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Invalid graceDays");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        if (expiresAt == null || !expiresAt.isAfter(now)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "expiresAt must be in the future");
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
        UUID licenseId = UUID.randomUUID();
        SigningKeyRecord signingKey = signingKeys.current();
        Map<String, Object> payload = LicenseDocuments.payload(
                licenseId,
                customer.id(),
                customer.name(),
                instance.editionCode(),
                plan.trim(),
                now,
                expiresAt,
                graceDays,
                version);
        PrivateKey privateKey = Ed25519Keys.decodePrivateKey(signingKey.privateKey());
        LicenseDocuments.Signed signed = LicenseDocuments.sign(payload, signingKey.keyId(), privateKey);
        License license = new License(
                licenseId,
                customer.id(),
                instanceId,
                instance.editionCode(),
                plan.trim(),
                "ISSUED",
                now,
                expiresAt,
                graceDays,
                version,
                signingKey.keyId(),
                signed.document(),
                signed.documentHash(),
                actorId,
                null,
                null);
        store.insert(license, CanonicalJson.of(signed.document()));
        store.insertEvent(licenseId, "ISSUED", actorId.toString(), now, "{}");
        var operation = operations.record(
                OP_ISSUE, "LICENSE", licenseId.toString(), actorId, reason, "L2", key,
                "license:" + licenseId);
        audit.append(
                actorType,
                actorId.toString(),
                "LICENSE_ISSUED",
                "LICENSE",
                licenseId.toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "instanceId", instanceId.toString(),
                        "edition", instance.editionCode(),
                        "licenseVersion", Integer.toString(version),
                        "source", "PORTAL"));
        return license;
    }

    @Transactional
    public License revoke(
            OperatorPrincipal principal,
            UUID licenseId,
            String reason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<License> replay = replayRevoke(key);
        if (replay.isPresent()) {
            return replay.get();
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        License license = require(licenseId);
        if (license.isRevoked()) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "License is already revoked");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        if (store.revoke(licenseId, now, reason) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "License is already revoked");
        }
        store.insertEvent(licenseId, "REVOKED", principal.operatorId().toString(), now, "{}");
        var operation = operations.record(
                OP_REVOKE, "LICENSE", licenseId.toString(), principal.operatorId(), reason, "L2", key,
                "license:" + licenseId);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "LICENSE_REVOKED",
                "LICENSE",
                licenseId.toString(),
                Map.of("operationId", operation.id().toString(), "instanceId", license.instanceId().toString()));
        return require(licenseId);
    }

    public List<License> list(Instant before, int limit, String editionCode) {
        String normalized = editionCode == null || editionCode.isBlank()
                ? null
                : com.authority.cc.editions.domain.EditionCodes.normalize(editionCode);
        return store.list(before, limit, normalized);
    }

    public License require(UUID id) {
        return store.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "License not found"));
    }

    public List<LicenseEvent> eventsOf(UUID licenseId) {
        return store.listEvents(licenseId).stream()
                .map(e -> new LicenseEvent(e.id(), e.type(), e.actorId(), e.occurredAt(), e.metadata()))
                .toList();
    }

    public Optional<License> latestForInstance(UUID instanceId) {
        return store.findLatestByInstance(instanceId);
    }

    public CurrentLicense currentForInstance(UUID instanceId) {
        Optional<License> latest = store.findLatestByInstance(instanceId);
        Instant now = Instant.now();
        LicenseState state = latest
                .map(l -> LicenseState.derive(true, l.isRevoked(), l.expiresAt(), l.graceDays(), now))
                .orElse(LicenseState.NONE);
        Map<String, Object> document = state.servesDocument() ? latest.get().document() : null;
        return new CurrentLicense(state, document);
    }

    public LicenseState stateOf(License license) {
        return LicenseState.derive(true, license.isRevoked(), license.expiresAt(), license.graceDays(), Instant.now());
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

    private Optional<License> replayIssue(String key) {
        return replay(key, OP_ISSUE);
    }

    private Optional<License> replayRevoke(String key) {
        return replay(key, OP_REVOKE);
    }

    private Optional<License> replay(String key, String expectedType) {
        var existing = operations.findByIdempotencyKey(key);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        if (!expectedType.equals(existing.get().operationType())) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotency key already used for another operation");
        }
        String reference = existing.get().resultReference();
        if (reference == null || !reference.startsWith("license:")) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotent operation result is unavailable");
        }
        return Optional.of(require(UUID.fromString(reference.substring("license:".length()))));
    }

    public record CurrentLicense(LicenseState state, Map<String, Object> document) {}

    public record LicenseEvent(long id, String type, String actorId, Instant occurredAt, Map<String, Object> metadata) {}
}
