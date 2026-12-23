package com.authority.cc.portal.infrastructure.http;

import com.authority.cc.billing.application.BillingService;
import com.authority.cc.billing.application.BillingService.InvoiceView;
import com.authority.cc.billing.application.BillingService.InvoicesPage;
import com.authority.cc.billing.application.BillingService.SubscriptionsPage;
import com.authority.cc.instances.application.InstanceService;
import com.authority.cc.instances.application.InstanceService.IssuedToken;
import com.authority.cc.instances.domain.EnrollmentToken;
import com.authority.cc.instances.domain.ManagedInstance;
import com.authority.cc.licensing.application.LicenseService;
import com.authority.cc.licensing.domain.LicenseState;
import com.authority.cc.portal.application.PortalAccountService;
import com.authority.cc.portal.application.PortalAccountService.AuthenticatedPortalSession;
import com.authority.cc.portal.application.PortalCheckoutService;
import com.authority.cc.portal.domain.PortalCheckout;
import com.authority.cc.shared.error.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Espace client self-service : compte, commandes, abonnements, factures et instances. */
@RestController
@RequestMapping("/control/v1/account")
public class PortalAccountController {

    private final PortalAccountService accounts;
    private final PortalCheckoutService checkouts;
    private final BillingService billing;
    private final InstanceService instances;
    private final LicenseService licenses;

    public PortalAccountController(
            PortalAccountService accounts,
            PortalCheckoutService checkouts,
            BillingService billing,
            InstanceService instances,
            LicenseService licenses) {
        this.accounts = accounts;
        this.checkouts = checkouts;
        this.billing = billing;
        this.instances = instances;
        this.licenses = licenses;
    }

    @GetMapping("/me")
    public MeResponse me(HttpServletRequest http) {
        AuthenticatedPortalSession session = accounts.authenticate(http);
        String csrfToken = accounts.rotateCsrf(session);
        return new MeResponse(
                session.account().id(),
                session.customer().id(),
                session.account().email(),
                session.account().displayName(),
                session.customer().name(),
                session.customer().status(),
                csrfToken,
                session.expiresAt());
    }

    @GetMapping("/checkouts")
    public List<PortalCheckout> listCheckouts(
            @RequestParam(defaultValue = "50") int limit, HttpServletRequest http) {
        return checkouts.listForAccount(accounts.authenticate(http), limit);
    }

    @GetMapping("/checkouts/{id}")
    public PortalCheckout getCheckout(@PathVariable UUID id, HttpServletRequest http) {
        return checkouts.requireForAccount(accounts.authenticate(http), id);
    }

    @PostMapping("/checkouts")
    public ResponseEntity<PortalCheckout> createCheckout(
            @Valid @RequestBody CreateCheckoutRequest request, HttpServletRequest http) {
        AuthenticatedPortalSession session = accounts.authenticate(http);
        accounts.requireCsrf(http, session);
        PortalCheckout created = checkouts.create(session, request.planId(), request.editionCode(), request.instanceName());
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PostMapping("/checkouts/{id}/cancel")
    public PortalCheckout cancelCheckout(@PathVariable UUID id, HttpServletRequest http) {
        AuthenticatedPortalSession session = accounts.authenticate(http);
        accounts.requireCsrf(http, session);
        return checkouts.cancelForAccount(session, id);
    }

    @GetMapping("/subscriptions")
    public SubscriptionsPage subscriptions(
            @RequestParam(defaultValue = "50") int limit, HttpServletRequest http) {
        AuthenticatedPortalSession session = accounts.authenticate(http);
        return billing.subscriptions(null, session.customer().id(), null, null, limit);
    }

    @GetMapping("/invoices")
    public InvoicesPage invoices(@RequestParam(defaultValue = "50") int limit, HttpServletRequest http) {
        AuthenticatedPortalSession session = accounts.authenticate(http);
        return billing.invoices(null, session.customer().id(), null, null, null, limit);
    }

    @GetMapping("/invoices/{id}")
    public InvoiceView invoice(@PathVariable UUID id, HttpServletRequest http) {
        AuthenticatedPortalSession session = accounts.authenticate(http);
        InvoiceView invoice = billing.invoice(id);
        if (!session.customer().id().equals(invoice.customerId())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Invoice not found");
        }
        return invoice;
    }

    @GetMapping("/instances")
    public List<PortalInstanceView> instances(
            @RequestParam(defaultValue = "50") int limit, HttpServletRequest http) {
        AuthenticatedPortalSession session = accounts.authenticate(http);
        return instances.listByCustomer(session.customer().id(), limit).stream()
                .map(this::toInstanceView)
                .toList();
    }

    @PostMapping("/instances/{id}/enrollment-tokens")
    public ResponseEntity<IssuedTokenView> issueEnrollmentToken(
            @PathVariable UUID id,
            @Valid @RequestBody(required = false) IssueTokenRequest request,
            HttpServletRequest http) {
        AuthenticatedPortalSession session = accounts.authenticate(http);
        accounts.requireCsrf(http, session);
        String reason = request == null || request.reason() == null || request.reason().isBlank()
                ? "Téléchargement d'une instance depuis le portail client"
                : request.reason().trim();
        IssuedToken issued =
                instances.issueTokenForCustomer(session.account().id(), session.customer().id(), id, reason);
        EnrollmentToken token = issued.token();
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new IssuedTokenView(
                        token.id(),
                        token.instanceId(),
                        token.effectiveStatus(Instant.now()),
                        token.expiresAt(),
                        issued.rawToken()));
    }

    private PortalInstanceView toInstanceView(ManagedInstance instance) {
        LicenseState licenseState = licenses.currentForInstance(instance.id()).state();
        return new PortalInstanceView(
                instance.id(),
                instance.name(),
                instance.editionCode(),
                instance.environment(),
                instance.status(),
                instance.createdAt(),
                licenseState);
    }

    public record CreateCheckoutRequest(
            @NotNull UUID planId, @Size(max = 30) String editionCode, @Size(max = 120) String instanceName) {}

    public record IssueTokenRequest(@Size(max = 500) String reason) {}

    public record MeResponse(
            UUID accountId,
            UUID customerId,
            String email,
            String displayName,
            String companyName,
            String customerStatus,
            String csrfToken,
            Instant expiresAt) {}

    public record PortalInstanceView(
            UUID id,
            String name,
            String editionCode,
            String environment,
            String status,
            Instant createdAt,
            LicenseState licenseState) {}

    public record IssuedTokenView(
            UUID id, UUID instanceId, String status, Instant expiresAt, String token) {}
}
