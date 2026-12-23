package com.authority.cc.portal.application;

import com.authority.cc.billing.application.BillingService;
import com.authority.cc.billing.application.BillingService.PlanView;
import com.authority.cc.billing.domain.BillingMath;
import com.authority.cc.editions.application.EditionService;
import com.authority.cc.editions.domain.Edition;
import com.authority.cc.editions.domain.EditionCodes;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.StepUpService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.portal.application.PortalAccountService.AuthenticatedPortalSession;
import com.authority.cc.portal.domain.PortalCheckout;
import com.authority.cc.portal.domain.PortalRules;
import com.authority.cc.portal.infrastructure.payment.StripeGateway;
import com.authority.cc.portal.infrastructure.persistence.PortalStore;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.error.ApiException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PortalCheckoutService {

    private static final String OP_CONFIRM = "PORTAL_CHECKOUT_CONFIRM";
    private static final String OP_CANCEL = "PORTAL_CHECKOUT_CANCEL";
    private static final String REF_CHECKOUT = "portal-checkout:";

    private final PortalStore store;
    private final BillingService billing;
    private final EditionService editions;
    private final StripeGateway stripe;
    private final PortalProvisioningService provisioning;
    private final StepUpService stepUp;
    private final OperationService operations;
    private final AuditService audit;
    private final String paymentMode;

    public PortalCheckoutService(
            PortalStore store,
            BillingService billing,
            EditionService editions,
            StripeGateway stripe,
            PortalProvisioningService provisioning,
            StepUpService stepUp,
            OperationService operations,
            AuditService audit,
            @Value("${cc.portal.payment-mode:auto}") String paymentMode) {
        this.store = store;
        this.billing = billing;
        this.editions = editions;
        this.stripe = stripe;
        this.provisioning = provisioning;
        this.stepUp = stepUp;
        this.operations = operations;
        this.audit = audit;
        this.paymentMode = paymentMode == null || paymentMode.isBlank()
                ? "auto"
                : paymentMode.trim().toLowerCase(Locale.ROOT);
    }

    public PortalCheckout create(
            AuthenticatedPortalSession session, UUID planId, String rawEditionCode, String rawInstanceName) {
        if (planId == null) {
            throw invalid("planId is required");
        }
        PlanView plan = billing.plan(planId);
        if (!"ACTIVE".equals(plan.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Plan is not active");
        }
        String editionCode = resolveEdition(plan, rawEditionCode);
        String instanceName = normalizeInstanceName(rawInstanceName, plan.name(), session.customer().name());
        String provider = chooseProvider();
        LocalDate periodStart = LocalDate.now(ZoneOffset.UTC);
        LocalDate periodEnd = PortalRules.periodEnd(periodStart, plan.interval());
        long subtotal = BillingMath.subtotalMinor(plan.unitAmountMinor(), 1);
        long tax = BillingMath.taxMinor(subtotal, plan.taxRateBp());
        long total = Math.addExact(subtotal, tax);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        PortalCheckout checkout = new PortalCheckout(
                UUID.randomUUID(),
                session.account().id(),
                session.customer().id(),
                plan.id(),
                plan.code(),
                plan.name(),
                editionCode,
                instanceName,
                plan.currency(),
                plan.interval(),
                plan.unitAmountMinor(),
                plan.taxRateBp(),
                1,
                subtotal,
                tax,
                total,
                periodStart,
                periodEnd,
                PortalCheckout.STATUS_PENDING,
                provider,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                now,
                now,
                null,
                null);
        store.insertCheckout(checkout);
        audit.append(
                "CUSTOMER",
                session.account().id().toString(),
                "PORTAL_CHECKOUT_CREATED",
                "PORTAL_CHECKOUT",
                checkout.id().toString(),
                Map.of(
                        "planCode", plan.code(),
                        "edition", editionCode,
                        "provider", provider,
                        "totalMinor", String.valueOf(total),
                        "currency", plan.currency()));
        if (!PortalCheckout.PROVIDER_STRIPE.equals(provider)) {
            return checkout;
        }
        try {
            StripeGateway.StripeSession stripeSession =
                    stripe.createCheckoutSession(checkout, session.account().email());
            Instant updatedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
            if (store.updateProviderSession(checkout.id(), stripeSession.id(), stripeSession.url(), updatedAt) != 1) {
                throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Checkout status changed concurrently");
            }
            audit.append(
                    "CUSTOMER",
                    session.account().id().toString(),
                    "PORTAL_CHECKOUT_SESSION_OPENED",
                    "PORTAL_CHECKOUT",
                    checkout.id().toString(),
                    Map.of("provider", "STRIPE"));
            return store.findCheckoutById(checkout.id()).orElseThrow();
        } catch (ApiException e) {
            store.markCheckoutFailed(checkout.id(), Instant.now().truncatedTo(ChronoUnit.MICROS));
            audit.appendAlways(
                    "CUSTOMER",
                    session.account().id().toString(),
                    "PORTAL_CHECKOUT_FAILED",
                    "PORTAL_CHECKOUT",
                    checkout.id().toString(),
                    Map.of("reason", e.code()));
            throw e;
        }
    }

    public List<PortalCheckout> listForAccount(AuthenticatedPortalSession session, int limit) {
        return store.listCheckoutsByAccount(session.account().id(), Math.max(1, Math.min(limit, 100)));
    }

    public PortalCheckout requireForAccount(AuthenticatedPortalSession session, UUID checkoutId) {
        PortalCheckout checkout = store.findCheckoutById(checkoutId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Checkout not found"));
        if (!checkout.accountId().equals(session.account().id())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Checkout not found");
        }
        return checkout;
    }

    @Transactional
    public PortalCheckout cancelForAccount(AuthenticatedPortalSession session, UUID checkoutId) {
        PortalCheckout checkout = store.lockCheckoutById(checkoutId)
                .filter(c -> c.accountId().equals(session.account().id()))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Checkout not found"));
        if (!checkout.isPending()) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Checkout is not pending");
        }
        if (!PortalCheckout.PROVIDER_MANUAL.equals(checkout.provider())) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "A hosted card checkout cannot be cancelled from the portal");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        if (store.markCheckoutCancelled(checkout.id(), now) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Checkout status changed concurrently");
        }
        audit.append(
                "CUSTOMER",
                session.account().id().toString(),
                "PORTAL_CHECKOUT_CANCELLED",
                "PORTAL_CHECKOUT",
                checkout.id().toString(),
                Map.of("source", "CUSTOMER"));
        return store.findCheckoutById(checkout.id()).orElseThrow();
    }

    public List<PortalCheckout> listAll(String rawStatus, int limit) {
        String status;
        try {
            status = PortalRules.normalizeCheckoutStatus(rawStatus);
        } catch (IllegalArgumentException e) {
            throw invalid(e.getMessage());
        }
        return store.listCheckouts(status, Math.max(1, Math.min(limit, 100)));
    }

    public PortalCheckout require(UUID id) {
        return store.findCheckoutById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Checkout not found"));
    }

    @Transactional
    public PortalCheckout confirmManual(
            OperatorPrincipal principal,
            UUID checkoutId,
            String rawReference,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<PortalCheckout> replay = replay(key, OP_CONFIRM);
        if (replay.isPresent()) {
            return replay.get();
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        String reference = normalizeReference(rawReference, checkoutId);
        PortalCheckout completed = provisioning.complete(
                checkoutId,
                PortalCheckout.PROVIDER_MANUAL,
                principal.operatorId(),
                "OPERATOR",
                "BANK_TRANSFER",
                reference,
                reason,
                "Confirmation manuelle d'un paiement hors ligne",
                "OPERATOR_MANUAL");
        var operation = operations.record(
                OP_CONFIRM,
                "PORTAL_CHECKOUT",
                checkoutId.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_CHECKOUT + checkoutId);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "PORTAL_CHECKOUT_CONFIRMED_MANUALLY",
                "PORTAL_CHECKOUT",
                checkoutId.toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "paymentReference", reference,
                        "invoiceId", String.valueOf(completed.invoiceId())));
        return completed;
    }

    @Transactional
    public PortalCheckout cancelByOperator(
            OperatorPrincipal principal,
            UUID checkoutId,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<PortalCheckout> replay = replay(key, OP_CANCEL);
        if (replay.isPresent()) {
            return replay.get();
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        PortalCheckout checkout = store.lockCheckoutById(checkoutId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Checkout not found"));
        if (!checkout.isPending()) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Checkout is not pending");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        if (store.markCheckoutCancelled(checkoutId, now) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Checkout status changed concurrently");
        }
        var operation = operations.record(
                OP_CANCEL,
                "PORTAL_CHECKOUT",
                checkoutId.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_CHECKOUT + checkoutId);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "PORTAL_CHECKOUT_CANCELLED",
                "PORTAL_CHECKOUT",
                checkoutId.toString(),
                Map.of("operationId", operation.id().toString(), "source", "OPERATOR"));
        return store.findCheckoutById(checkoutId).orElseThrow();
    }

    private String resolveEdition(PlanView plan, String rawEditionCode) {
        String requested = rawEditionCode == null || rawEditionCode.isBlank()
                ? null
                : EditionCodes.normalize(rawEditionCode);
        if (plan.editionCode() != null) {
            if (requested != null && !requested.equals(plan.editionCode())) {
                throw invalid("The plan is restricted to edition " + plan.editionCode());
            }
            Edition edition = editions.requireActive(plan.editionCode());
            return edition.code();
        }
        if (requested == null) {
            throw invalid("editionCode is required for a plan available on all editions");
        }
        Edition edition = editions.requireActive(requested);
        return edition.code();
    }

    private String chooseProvider() {
        if ("stripe".equals(paymentMode)) {
            if (!stripe.configured()) {
                throw new ApiException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "CC.PAYMENT_PROVIDER_DISABLED",
                        "Stripe is not configured on this server");
            }
            return PortalCheckout.PROVIDER_STRIPE;
        }
        if ("manual".equals(paymentMode)) {
            return PortalCheckout.PROVIDER_MANUAL;
        }
        if ("auto".equals(paymentMode)) {
            return stripe.configured() ? PortalCheckout.PROVIDER_STRIPE : PortalCheckout.PROVIDER_MANUAL;
        }
        throw new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE, "CC.PAYMENT_PROVIDER_DISABLED", "Invalid payment mode configuration");
    }

    private static String normalizeInstanceName(String raw, String planName, String customerName) {
        String value = raw == null || raw.isBlank() ? planName + " — " + customerName : raw.trim();
        if (value.length() < 2 || value.length() > 120) {
            throw invalid("instanceName must contain 2 to 120 characters");
        }
        return value;
    }

    private static String normalizeReference(String raw, UUID checkoutId) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            value = "MANUAL-" + checkoutId;
        }
        if (value.length() > 120) {
            throw invalid("payment reference is too long");
        }
        return value;
    }

    private Optional<PortalCheckout> replay(String key, String expectedType) {
        var existing = operations.findByIdempotencyKey(key);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        if (!expectedType.equals(existing.get().operationType())) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotency key already used for another operation");
        }
        String reference = existing.get().resultReference();
        if (reference == null || !reference.startsWith(REF_CHECKOUT)) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotent operation result is unavailable");
        }
        return Optional.of(require(UUID.fromString(reference.substring(REF_CHECKOUT.length()))));
    }

    private static String requireIdempotencyKey(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.IDEMPOTENCY_REQUIRED", "Idempotency-Key header is required");
        }
        String key = raw.trim();
        if (key.length() > 200) {
            throw invalid("Idempotency-Key is too long");
        }
        return key;
    }

    private static String requireReason(String raw) {
        String reason = raw == null ? "" : raw.trim();
        if (reason.length() < 8 || reason.length() > 500) {
            throw invalid("reason must contain 8 to 500 characters");
        }
        return reason;
    }

    private static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", detail);
    }
}
