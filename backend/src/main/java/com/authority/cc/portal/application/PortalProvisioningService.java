package com.authority.cc.portal.application;

import com.authority.cc.billing.application.BillingService;
import com.authority.cc.billing.application.BillingService.InvoiceView;
import com.authority.cc.billing.application.BillingService.SubscriptionView;
import com.authority.cc.instances.application.InstanceService;
import com.authority.cc.instances.domain.ManagedInstance;
import com.authority.cc.licensing.application.LicenseService;
import com.authority.cc.licensing.domain.License;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.portal.domain.PortalCheckout;
import com.authority.cc.portal.infrastructure.persistence.PortalStore;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.error.ApiException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Provisioning transactionnel d'un checkout payé : abonnement, facture, encaissement, instance et licence signée. */
@Service
public class PortalProvisioningService {

    private static final String OP_CHECKOUT_COMPLETE = "PORTAL_CHECKOUT_COMPLETE";

    private final PortalStore store;
    private final BillingService billing;
    private final InstanceService instances;
    private final LicenseService licenses;
    private final OperationService operations;
    private final AuditService audit;
    private final int licenseGraceDays;

    public PortalProvisioningService(
            PortalStore store,
            BillingService billing,
            InstanceService instances,
            LicenseService licenses,
            OperationService operations,
            AuditService audit,
            @Value("${cc.portal.license-grace-days:7}") int licenseGraceDays) {
        this.store = store;
        this.billing = billing;
        this.instances = instances;
        this.licenses = licenses;
        this.operations = operations;
        this.audit = audit;
        this.licenseGraceDays = Math.max(0, Math.min(licenseGraceDays, 365));
    }

    @Transactional
    public PortalCheckout complete(
            UUID checkoutId,
            String expectedProvider,
            UUID actorId,
            String actorType,
            String paymentMethod,
            String paymentReference,
            String reason,
            String note,
            String source) {
        PortalCheckout checkout = store.lockCheckoutById(checkoutId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Checkout not found"));
        if (checkout.isCompleted()) {
            return checkout;
        }
        if (!checkout.isPending()) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Checkout is not pending");
        }
        if (expectedProvider != null && !expectedProvider.equals(checkout.provider())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Checkout provider mismatch");
        }
        if (!checkout.periodEnd().isAfter(LocalDate.now(ZoneOffset.UTC))) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Checkout period has expired");
        }
        String billingReason = normalizeReason(reason, checkout);
        String key = "portal-checkout:" + checkout.id();
        SubscriptionView subscription = billing.provisionSubscription(
                actorId,
                actorType,
                checkout.customerId(),
                checkout.planId(),
                checkout.quantity(),
                checkout.periodStart(),
                billingReason,
                key + ":subscription");
        InvoiceView invoice = billing.provisionInvoice(
                actorId,
                actorType,
                subscription.id(),
                checkout.periodStart(),
                checkout.periodEnd(),
                billingReason,
                key + ":invoice");
        if (invoice.totalMinor() != checkout.totalMinor()
                || !invoice.currency().equals(checkout.currency())) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Invoice total does not match the checkout amount");
        }
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        billing.provisionIssueInvoice(
                actorId, actorType, invoice.id(), today, billingReason, key + ":invoice-issue");
        billing.provisionRecordPayment(
                actorId,
                actorType,
                invoice.id(),
                checkout.totalMinor(),
                paymentMethod,
                paymentReference,
                today,
                note,
                billingReason,
                key + ":payment");
        ManagedInstance instance = instances.provision(
                actorId,
                actorType,
                checkout.customerId(),
                checkout.instanceName(),
                checkout.editionCode(),
                "production",
                billingReason);
        Instant expiresAt = checkout.periodEnd().atStartOfDay(ZoneOffset.UTC).toInstant();
        License license = licenses.issueForActor(
                actorId,
                actorType,
                instance.id(),
                checkout.planCode(),
                expiresAt,
                licenseGraceDays,
                billingReason,
                key + ":license");
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        if (store.markCheckoutCompleted(
                        checkout.id(),
                        subscription.id(),
                        invoice.id(),
                        instance.id(),
                        license.id(),
                        paymentReference,
                        now)
                != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Checkout status changed concurrently");
        }
        var operation = operations.record(
                OP_CHECKOUT_COMPLETE,
                "PORTAL_CHECKOUT",
                checkout.id().toString(),
                actorId,
                billingReason,
                "L2",
                key + ":complete",
                "portal-checkout:" + checkout.id());
        audit.append(
                actorType,
                actorId.toString(),
                "PORTAL_CHECKOUT_COMPLETED",
                "PORTAL_CHECKOUT",
                checkout.id().toString(),
                Map.ofEntries(
                        Map.entry("operationId", operation.id().toString()),
                        Map.entry("accountId", checkout.accountId().toString()),
                        Map.entry("customerId", checkout.customerId().toString()),
                        Map.entry("provider", checkout.provider()),
                        Map.entry("paymentMethod", paymentMethod),
                        Map.entry("source", source),
                        Map.entry("subscriptionId", subscription.id().toString()),
                        Map.entry("invoiceId", invoice.id().toString()),
                        Map.entry("instanceId", instance.id().toString()),
                        Map.entry("licenseId", license.id().toString()),
                        Map.entry("totalMinor", String.valueOf(checkout.totalMinor())),
                        Map.entry("currency", checkout.currency())));
        return store.findCheckoutById(checkout.id()).orElseThrow();
    }

    private static String normalizeReason(String reason, PortalCheckout checkout) {
        String value = reason == null ? "" : reason.trim();
        if (value.length() < 8) {
            value = "Achat portail checkout " + checkout.id();
        }
        if (value.length() > 500) {
            value = value.substring(0, 500);
        }
        return value;
    }
}
