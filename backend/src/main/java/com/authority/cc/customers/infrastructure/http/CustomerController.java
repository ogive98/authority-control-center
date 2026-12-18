package com.authority.cc.customers.infrastructure.http;

import com.authority.cc.customers.application.CustomerService;
import com.authority.cc.customers.application.CustomerService.CustomerResult;
import com.authority.cc.customers.domain.PlatformCustomer;
import com.authority.cc.customers.domain.TenantReference;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.SessionContext;
import com.authority.cc.identity.application.SessionService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.shared.web.Cursors;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/operator/customers")
public class CustomerController {

    private final CustomerService customers;
    private final SessionService sessions;

    public CustomerController(CustomerService customers, SessionService sessions) {
        this.customers = customers;
        this.sessions = sessions;
    }

    @PostMapping
    public CustomerView create(
            @Valid @RequestBody CreateCustomerRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        CustomerResult result = customers.create(
                principal,
                request.name(),
                request.contactEmail(),
                request.tenantName(),
                request.reason(),
                stepUpCode);
        return CustomerView.from(result.customer(), result.tenant(), customers.tenantsOf(result.customer().id()));
    }

    @GetMapping
    public Page list(
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "25") int limit,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        int bounded = Math.max(1, Math.min(limit, 100));
        Instant before = Cursors.parse(cursor);
        List<PlatformCustomer> rows = customers.list(before, bounded + 1);
        boolean hasMore = rows.size() > bounded;
        List<PlatformCustomer> page = hasMore ? rows.subList(0, bounded) : rows;
        String next = hasMore ? Cursors.format(page.get(page.size() - 1).createdAt()) : null;
        List<CustomerView> items = page.stream()
                .map(c -> CustomerView.from(c, null, customers.tenantsOf(c.id())))
                .toList();
        return new Page(items, next);
    }

    @GetMapping("/{id}")
    public CustomerView get(@PathVariable UUID id, @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        PlatformCustomer customer = customers.require(id);
        return CustomerView.from(customer, null, customers.tenantsOf(customer.id()));
    }

    @PostMapping("/{id}/tenants")
    public TenantView addTenant(
            @PathVariable UUID id,
            @Valid @RequestBody CreateTenantRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return TenantView.from(customers.addTenant(principal, id, request.name(), request.reason(), stepUpCode));
    }

    @PostMapping("/{id}/status")
    public CustomerView updateStatus(
            @PathVariable UUID id,
            @Valid @RequestBody CustomerStatusRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        PlatformCustomer customer =
                customers.updateStatus(principal, id, request.status(), request.reason(), stepUpCode);
        return CustomerView.from(customer, null, customers.tenantsOf(customer.id()));
    }

    public record CreateCustomerRequest(
            @NotBlank @Size(max = 120) String name,
            @Email @Size(max = 254) String contactEmail,
            @Size(max = 120) String tenantName,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record CreateTenantRequest(
            @NotBlank @Size(max = 120) String name,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record CustomerStatusRequest(
            @NotBlank @Size(max = 20) String status,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record Page(List<CustomerView> items, String nextCursor) {}

    public record TenantView(UUID id, String name, Instant createdAt) {
        static TenantView from(TenantReference tenant) {
            return tenant == null ? null : new TenantView(tenant.id(), tenant.name(), tenant.createdAt());
        }
    }

    public record CustomerView(
            UUID id,
            String name,
            String contactEmail,
            String status,
            Instant createdAt,
            TenantView tenant,
            List<TenantView> tenants) {
        static CustomerView from(PlatformCustomer c, TenantReference tenant, List<TenantReference> tenants) {
            return new CustomerView(
                    c.id(),
                    c.name(),
                    c.contactEmail(),
                    c.status(),
                    c.createdAt(),
                    TenantView.from(tenant),
                    tenants.stream().map(TenantView::from).toList());
        }
    }
}
