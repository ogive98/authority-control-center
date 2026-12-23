package com.authority.cc.customers.application;

import com.authority.cc.customers.domain.PlatformCustomer;
import com.authority.cc.customers.domain.TenantReference;
import com.authority.cc.customers.infrastructure.persistence.CustomerStore;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.StepUpService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.error.ApiException;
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
public class CustomerService {

    private final CustomerStore store;
    private final StepUpService stepUp;
    private final AuditService audit;
    private final OperationService operations;

    public CustomerService(
            CustomerStore store, StepUpService stepUp, AuditService audit, OperationService operations) {
        this.store = store;
        this.stepUp = stepUp;
        this.audit = audit;
        this.operations = operations;
    }

    @Transactional
    public CustomerResult create(
            OperatorPrincipal principal,
            String name,
            String contactEmail,
            String tenantName,
            String reason,
            String stepUpCode) {
        OperatorGuard.requireWrite(principal);
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        PlatformCustomer customer = new PlatformCustomer(
                UUID.randomUUID(), name.trim(), contactEmail == null ? null : contactEmail.trim(), "ACTIVE", now);
        store.insertCustomer(customer);
        TenantReference tenant = null;
        if (tenantName != null && !tenantName.isBlank()) {
            tenant = new TenantReference(UUID.randomUUID(), customer.id(), tenantName.trim(), now);
            store.insertTenant(tenant);
        }
        var operation = operations.record(
                "CUSTOMER_CREATE", "CUSTOMER", customer.id().toString(), principal.operatorId(), reason, "L1", null,
                "customer:" + customer.id());
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "CUSTOMER_CREATED",
                "CUSTOMER",
                customer.id().toString(),
                Map.of("operationId", operation.id().toString()));
        return new CustomerResult(customer, tenant);
    }

    @Transactional
    public TenantReference addTenant(
            OperatorPrincipal principal, UUID customerId, String name, String reason, String stepUpCode) {
        OperatorGuard.requireWrite(principal);
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        if (name == null || name.isBlank() || name.trim().length() > 120) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Invalid tenant name");
        }
        PlatformCustomer customer = require(customerId);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        TenantReference tenant = new TenantReference(UUID.randomUUID(), customer.id(), name.trim(), now);
        store.insertTenant(tenant);
        var operation = operations.record(
                "TENANT_CREATE", "TENANT", tenant.id().toString(), principal.operatorId(), reason, "L1", null,
                "tenant:" + tenant.id());
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "TENANT_CREATED",
                "TENANT",
                tenant.id().toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "customerId", customerId.toString()));
        return tenant;
    }

    @Transactional
    public PlatformCustomer updateStatus(
            OperatorPrincipal principal, UUID customerId, String status, String reason, String stepUpCode) {
        OperatorGuard.requireWrite(principal);
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        if (!"ACTIVE".equals(status) && !"DISABLED".equals(status)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "status must be ACTIVE or DISABLED");
        }
        PlatformCustomer customer = require(customerId);
        if (status.equals(customer.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Customer is already in this status");
        }
        if (store.updateStatus(customerId, status, customer.status()) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Customer status changed concurrently");
        }
        var operation = operations.record(
                "CUSTOMER_STATUS_CHANGE", "CUSTOMER", customerId.toString(), principal.operatorId(), reason, "L2",
                null, "customer:" + customerId);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "CUSTOMER_STATUS_CHANGED",
                "CUSTOMER",
                customerId.toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "status", status));
        return require(customerId);
    }

    @Transactional
    public PlatformCustomer provision(UUID actorId, String actorType, String name, String contactEmail, String reason) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        PlatformCustomer customer = new PlatformCustomer(
                UUID.randomUUID(), name.trim(), contactEmail == null ? null : contactEmail.trim(), "ACTIVE", now);
        store.insertCustomer(customer);
        var operation = operations.record(
                "CUSTOMER_CREATE", "CUSTOMER", customer.id().toString(), actorId, reason, "L1", null,
                "customer:" + customer.id());
        audit.append(
                actorType,
                actorId.toString(),
                "CUSTOMER_PROVISIONED",
                "CUSTOMER",
                customer.id().toString(),
                Map.of("operationId", operation.id().toString(), "source", "PORTAL"));
        return customer;
    }

    public List<PlatformCustomer> list(Instant before, int limit) {
        return store.list(before, limit);
    }

    public Optional<PlatformCustomer> findById(UUID id) {
        return store.findById(id);
    }

    public PlatformCustomer require(UUID id) {
        return store.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Customer not found"));
    }

    public List<TenantReference> tenantsOf(UUID customerId) {
        return store.findTenantsByCustomer(customerId);
    }

    public Optional<TenantReference> findTenant(UUID tenantId) {
        return store.findTenantById(tenantId);
    }

    public record CustomerResult(PlatformCustomer customer, TenantReference tenant) {}
}
