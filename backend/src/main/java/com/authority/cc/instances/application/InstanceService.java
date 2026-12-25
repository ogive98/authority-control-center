package com.authority.cc.instances.application;

import com.authority.cc.customers.application.CustomerService;
import com.authority.cc.customers.domain.PlatformCustomer;
import com.authority.cc.customers.domain.TenantReference;
import com.authority.cc.editions.application.EditionService;
import com.authority.cc.editions.domain.Edition;
import com.authority.cc.editions.domain.EditionCodes;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.StepUpService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.instances.domain.EnrollmentToken;
import com.authority.cc.instances.domain.EnrollmentTokens;
import com.authority.cc.instances.domain.Installation;
import com.authority.cc.instances.domain.ManagedInstance;
import com.authority.cc.instances.infrastructure.persistence.InstanceStore;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.error.ApiException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class InstanceService {

    private final InstanceStore store;
    private final CustomerService customers;
    private final EditionService editions;
    private final StepUpService stepUp;
    private final OperationService operations;
    private final AuditService audit;
    private final Duration tokenTtl;

    public InstanceService(
            InstanceStore store,
            CustomerService customers,
            EditionService editions,
            StepUpService stepUp,
            OperationService operations,
            AuditService audit,
            @Value("${cc.security.enrollment-token-ttl:PT24H}") Duration tokenTtl) {
        this.store = store;
        this.customers = customers;
        this.editions = editions;
        this.stepUp = stepUp;
        this.operations = operations;
        this.audit = audit;
        this.tokenTtl = tokenTtl;
    }

    @Transactional
    public ManagedInstance create(
            OperatorPrincipal principal,
            UUID customerId,
            UUID tenantId,
            String name,
            String editionCode,
            String environment,
            String reason,
            String stepUpCode) {
        OperatorGuard.requireWrite(principal);
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        Edition edition = editions.requireActive(editionCode);
        PlatformCustomer customer = customers.require(customerId);
        if (!"ACTIVE".equals(customer.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Customer is not active");
        }
        if (tenantId != null) {
            TenantReference tenant = customers.findTenant(tenantId)
                    .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Tenant not found"));
            if (!tenant.customerId().equals(customerId)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Tenant does not belong to customer");
            }
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        ManagedInstance instance = new ManagedInstance(
                UUID.randomUUID(), customerId, tenantId, name.trim(), edition.code(), environment.trim(), "PENDING",
                now, now);
        store.insertInstance(instance);
        var operation = operations.record(
                "INSTANCE_CREATE", "INSTANCE", instance.id().toString(), principal.operatorId(), reason, "L1", null,
                "instance:" + instance.id());
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "INSTANCE_CREATED",
                "INSTANCE",
                instance.id().toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "customerId", customerId.toString(),
                        "edition", edition.code()));
        return instance;
    }

    @Transactional
    public IssuedToken issueToken(
            OperatorPrincipal principal, UUID instanceId, String reason, String stepUpCode) {
        OperatorGuard.requireWrite(principal);
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        ManagedInstance instance = require(instanceId);
        if ("REVOKED".equals(instance.status()) || "DISABLED".equals(instance.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Instance is not active");
        }
        String raw = EnrollmentTokens.generate();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        UUID tokenId = UUID.randomUUID();
        Instant expiresAt = now.plus(tokenTtl);
        store.insertToken(tokenId, instanceId, EnrollmentTokens.hash(raw), expiresAt, now);
        var operation = operations.record(
                "ENROLLMENT_TOKEN_CREATE", "ENROLLMENT_TOKEN", tokenId.toString(), principal.operatorId(), reason,
                "L1", null, "enrollment-token:" + tokenId);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "ENROLLMENT_TOKEN_CREATED",
                "ENROLLMENT_TOKEN",
                tokenId.toString(),
                Map.of("operationId", operation.id().toString(), "instanceId", instanceId.toString()));
        EnrollmentToken token = store.findTokenById(tokenId).orElseThrow();
        return new IssuedToken(token, raw);
    }

    @Transactional
    public EnrollmentToken revokeToken(
            OperatorPrincipal principal, UUID instanceId, UUID tokenId, String reason, String stepUpCode) {
        OperatorGuard.requireWrite(principal);
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        require(instanceId);
        EnrollmentToken token = store.findTokenById(tokenId)
                .filter(t -> t.instanceId().equals(instanceId))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Enrollment token not found"));
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        if (store.revokeToken(tokenId, now) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Enrollment token is not active");
        }
        var operation = operations.record(
                "ENROLLMENT_TOKEN_REVOKE", "ENROLLMENT_TOKEN", tokenId.toString(), principal.operatorId(), reason,
                "L2", null, "enrollment-token:" + tokenId);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "ENROLLMENT_TOKEN_REVOKED",
                "ENROLLMENT_TOKEN",
                tokenId.toString(),
                Map.of("operationId", operation.id().toString(), "instanceId", instanceId.toString()));
        return store.findTokenById(tokenId).orElseThrow();
    }

    @Transactional
    public ManagedInstance provision(
            UUID actorId,
            String actorType,
            UUID customerId,
            String name,
            String editionCode,
            String environment,
            String reason) {
        Edition edition = editions.requireActive(editionCode);
        PlatformCustomer customer = customers.require(customerId);
        if (!"ACTIVE".equals(customer.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Customer is not active");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        ManagedInstance instance = new ManagedInstance(
                UUID.randomUUID(), customerId, null, name.trim(), edition.code(), environment.trim(), "PENDING",
                now, now);
        store.insertInstance(instance);
        var operation = operations.record(
                "INSTANCE_CREATE", "INSTANCE", instance.id().toString(), actorId, reason, "L1", null,
                "instance:" + instance.id());
        audit.append(
                actorType,
                actorId.toString(),
                "INSTANCE_CREATED",
                "INSTANCE",
                instance.id().toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "customerId", customerId.toString(),
                        "edition", edition.code(),
                        "source", "PORTAL"));
        return instance;
    }

    @Transactional
    public IssuedToken issueTokenForCustomer(UUID actorId, UUID customerId, UUID instanceId, String reason) {
        ManagedInstance instance = require(instanceId);
        if (!instance.customerId().equals(customerId)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Instance not found");
        }
        if ("REVOKED".equals(instance.status()) || "DISABLED".equals(instance.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Instance is not active");
        }
        String raw = EnrollmentTokens.generate();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        UUID tokenId = UUID.randomUUID();
        Instant expiresAt = now.plus(tokenTtl);
        store.insertToken(tokenId, instanceId, EnrollmentTokens.hash(raw), expiresAt, now);
        var operation = operations.record(
                "ENROLLMENT_TOKEN_CREATE", "ENROLLMENT_TOKEN", tokenId.toString(), actorId, reason, "L1", null,
                "enrollment-token:" + tokenId);
        audit.append(
                "CUSTOMER",
                actorId.toString(),
                "ENROLLMENT_TOKEN_CREATED",
                "ENROLLMENT_TOKEN",
                tokenId.toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "instanceId", instanceId.toString(),
                        "source", "PORTAL"));
        EnrollmentToken token = store.findTokenById(tokenId).orElseThrow();
        return new IssuedToken(token, raw);
    }

    public List<ManagedInstance> listByCustomer(UUID customerId, int limit) {
        return store.listInstancesByCustomer(customerId, Math.max(1, Math.min(limit, 100)));
    }

    public Installation revokeInstallation(
            OperatorPrincipal principal,
            UUID installationId,
            String reason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.IDEMPOTENCY_REQUIRED", "Idempotency-Key header is required");
        }
        var existing = operations.findByIdempotencyKey(idempotencyKey.trim());
        if (existing.isPresent()) {
            if (!"INSTALLATION_REVOKE".equals(existing.get().operationType())) {
                throw new ApiException(
                        HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotency key already used for another operation");
            }
            return findInstallation(UUID.fromString(existing.get().targetId()))
                    .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Installation not found"));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        Installation installation = findInstallation(installationId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Installation not found"));
        if (!"ACTIVE".equals(installation.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Installation is not active");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        store.revokeInstallation(installationId, now, reason);
        if (store.countActiveInstallations(installation.instanceId(), installationId) == 0) {
            store.updateInstanceStatus(installation.instanceId(), "REVOKED", now);
        }
        var operation = operations.record(
                "INSTALLATION_REVOKE", "INSTALLATION", installationId.toString(), principal.operatorId(), reason,
                "L2", idempotencyKey.trim(), "installation:" + installationId);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "INSTALLATION_REVOKED",
                "INSTALLATION",
                installationId.toString(),
                Map.of("operationId", operation.id().toString(), "instanceId", installation.instanceId().toString()));
        return findInstallation(installationId).orElseThrow();
    }

    @Transactional
    public Installation rotateInstallationKey(
            OperatorPrincipal principal,
            UUID installationId,
            String publicKey,
            String reason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.IDEMPOTENCY_REQUIRED", "Idempotency-Key header is required");
        }
        var existing = operations.findByIdempotencyKey(idempotencyKey.trim());
        if (existing.isPresent()) {
            if (!"INSTALLATION_KEY_ROTATE".equals(existing.get().operationType())) {
                throw new ApiException(
                        HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotency key already used for another operation");
            }
            return findInstallation(UUID.fromString(existing.get().targetId()))
                    .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Installation not found"));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        Installation installation = findInstallation(installationId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Installation not found"));
        if (!"ACTIVE".equals(installation.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Installation is not active");
        }
        String normalizedKey = publicKey.trim();
        try {
            Ed25519Keys.decodePublicKey(normalizedKey);
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Invalid installation public key");
        }
        String previousFingerprint = Ed25519Keys.fingerprint(installation.publicKey());
        String nextFingerprint = Ed25519Keys.fingerprint(normalizedKey);
        if (previousFingerprint.equals(nextFingerprint)) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Installation already uses this key");
        }
        if (store.rotateInstallationKey(installationId, normalizedKey) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Installation status changed concurrently");
        }
        var operation = operations.record(
                "INSTALLATION_KEY_ROTATE", "INSTALLATION", installationId.toString(), principal.operatorId(), reason,
                "L2", idempotencyKey.trim(), "installation:" + installationId);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "INSTALLATION_KEY_ROTATED",
                "INSTALLATION",
                installationId.toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "instanceId", installation.instanceId().toString(),
                        "keyFingerprint", nextFingerprint,
                        "previousKeyFingerprint", previousFingerprint));
        return findInstallation(installationId).orElseThrow();
    }

    @Transactional
    public ManagedInstance updateStatus(
            OperatorPrincipal principal, UUID instanceId, String status, String reason, String stepUpCode) {
        OperatorGuard.requireWrite(principal);
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        if (!"ACTIVE".equals(status) && !"DISABLED".equals(status)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "status must be ACTIVE or DISABLED");
        }
        ManagedInstance instance = require(instanceId);
        if ("REVOKED".equals(instance.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Instance is revoked");
        }
        if (status.equals(instance.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Instance is already in this status");
        }
        if ("ACTIVE".equals(status) && "PENDING".equals(instance.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Instance is waiting for enrollment");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        if (store.updateInstanceStatus(instanceId, status, now) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Instance status changed concurrently");
        }
        var operation = operations.record(
                "INSTANCE_STATUS_CHANGE", "INSTANCE", instanceId.toString(), principal.operatorId(), reason, "L2",
                null, "instance:" + instanceId);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "INSTANCE_STATUS_CHANGED",
                "INSTANCE",
                instanceId.toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "edition", instance.editionCode(),
                        "status", status));
        return require(instanceId);
    }

    public List<ManagedInstance> list(Instant before, int limit, String editionCode) {
        String normalized = editionCode == null || editionCode.isBlank() ? null : EditionCodes.normalize(editionCode);
        return store.listInstances(before, limit, normalized);
    }

    public ManagedInstance require(UUID id) {
        return store.findInstanceById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Instance not found"));
    }

    public Optional<ManagedInstance> find(UUID id) {
        return store.findInstanceById(id);
    }

    public List<EnrollmentToken> tokensOf(UUID instanceId) {
        return store.listTokensByInstance(instanceId);
    }

    public List<Installation> installationsOf(UUID instanceId) {
        return store.listInstallationsByInstance(instanceId);
    }

    public Optional<Installation> findInstallation(UUID id) {
        return store.findInstallationById(id);
    }

    public record IssuedToken(EnrollmentToken token, String rawToken) {}
}
