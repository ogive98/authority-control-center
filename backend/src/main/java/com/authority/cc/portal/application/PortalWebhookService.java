package com.authority.cc.portal.application;

import com.authority.cc.portal.domain.PortalCheckout;
import com.authority.cc.portal.domain.StripeSignature;
import com.authority.cc.portal.infrastructure.persistence.PortalStore;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.error.ApiException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Réception des webhooks Stripe : signature vérifiée, événement idempotent, provisioning transactionnel. */
@Service
public class PortalWebhookService {

    private static final Logger log = LoggerFactory.getLogger(PortalWebhookService.class);
    private static final String PROVIDER = "STRIPE";

    private final PortalStore store;
    private final PortalProvisioningService provisioning;
    private final AuditService audit;
    private final ObjectMapper json;
    private final String webhookSecret;
    private final Duration tolerance;

    public PortalWebhookService(
            PortalStore store,
            PortalProvisioningService provisioning,
            AuditService audit,
            ObjectMapper json,
            @Value("${cc.portal.stripe-webhook-secret:}") String webhookSecret,
            @Value("${cc.portal.webhook-tolerance:PT5M}") Duration tolerance) {
        this.store = store;
        this.provisioning = provisioning;
        this.audit = audit;
        this.json = json;
        this.webhookSecret = webhookSecret == null ? "" : webhookSecret.trim();
        this.tolerance = tolerance;
    }

    @Transactional
    public WebhookResult handle(byte[] rawBody, String signatureHeader) {
        if (webhookSecret.isBlank()) {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "CC.PAYMENT_PROVIDER_DISABLED",
                    "Stripe webhooks are not configured on this server");
        }
        if (!StripeSignature.verify(rawBody, signatureHeader, webhookSecret, tolerance, Instant.now())) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.SIGNATURE_INVALID", "Invalid webhook signature");
        }
        JsonNode event;
        try {
            event = json.readTree(rawBody);
        } catch (Exception e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Malformed webhook payload");
        }
        String eventId = event.path("id").asText("");
        String eventType = event.path("type").asText("");
        if (eventId.isBlank() || eventType.isBlank() || eventId.length() > 200 || eventType.length() > 120) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Malformed webhook event");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Optional<UUID> eventRow = store.insertPaymentEvent(PROVIDER, eventId, eventType, null, now);
        if (eventRow.isEmpty()) {
            return new WebhookResult("DUPLICATE", null);
        }
        UUID rowId = eventRow.get();
        JsonNode object = event.path("data").path("object");
        String sessionId = object.path("id").asText("");
        if (sessionId.isBlank() || sessionId.length() > 255) {
            store.updatePaymentEvent(rowId, null, "REJECTED", "Missing session id", now);
            return new WebhookResult("REJECTED", null);
        }
        switch (eventType) {
            case "checkout.session.completed", "checkout.session.async_payment_succeeded" ->
                    completePaidCheckout(rowId, object, sessionId, eventType, now);
            case "checkout.session.expired" -> expireCheckout(rowId, sessionId, "EXPIRED", now);
            case "checkout.session.async_payment_failed" -> expireCheckout(rowId, sessionId, "FAILED", now);
            default -> {
                store.updatePaymentEvent(rowId, null, "IGNORED", "Unsupported event type", now);
                return new WebhookResult("IGNORED", null);
            }
        }
        return new WebhookResult("PROCESSED", null);
    }

    private void completePaidCheckout(
            UUID rowId, JsonNode object, String sessionId, String eventType, Instant now) {
        String paymentStatus = object.path("payment_status").asText("");
        if (!"paid".equals(paymentStatus)) {
            store.updatePaymentEvent(rowId, null, "IGNORED", "Payment not completed yet", now);
            return;
        }
        Optional<PortalCheckout> found = store.lockCheckoutByProviderSession(PROVIDER, sessionId);
        if (found.isEmpty()) {
            store.updatePaymentEvent(rowId, null, "REJECTED", "Unknown checkout session", now);
            audit.append(
                    "SYSTEM",
                    "stripe-webhook",
                    "PORTAL_CHECKOUT_WEBHOOK_REJECTED",
                    "PORTAL_CHECKOUT",
                    null,
                    Map.of("eventType", eventType, "reason", "UNKNOWN_SESSION"));
            return;
        }
        PortalCheckout checkout = found.get();
        if (checkout.isCompleted()) {
            store.updatePaymentEvent(rowId, checkout.id(), "PROCESSED", "Already completed", now);
            return;
        }
        if (!checkout.isPending()) {
            store.updatePaymentEvent(rowId, checkout.id(), "REJECTED", "Checkout is " + checkout.status(), now);
            return;
        }
        if (!amountMatches(object, checkout)) {
            store.markCheckoutFailed(checkout.id(), now);
            store.updatePaymentEvent(rowId, checkout.id(), "REJECTED", "Amount or currency mismatch", now);
            audit.append(
                    "SYSTEM",
                    "stripe-webhook",
                    "PORTAL_CHECKOUT_WEBHOOK_REJECTED",
                    "PORTAL_CHECKOUT",
                    checkout.id().toString(),
                    Map.of("eventType", eventType, "reason", "AMOUNT_MISMATCH"));
            log.warn("Stripe webhook rejected for checkout {}: amount or currency mismatch", checkout.id());
            return;
        }
        String referenceId = object.path("client_reference_id").asText("");
        String metadataId = object.path("metadata").path("checkout_id").asText("");
        if ((!referenceId.isBlank() && !referenceId.equals(checkout.id().toString()))
                || (!metadataId.isBlank() && !metadataId.equals(checkout.id().toString()))) {
            store.markCheckoutFailed(checkout.id(), now);
            store.updatePaymentEvent(rowId, checkout.id(), "REJECTED", "Checkout reference mismatch", now);
            audit.append(
                    "SYSTEM",
                    "stripe-webhook",
                    "PORTAL_CHECKOUT_WEBHOOK_REJECTED",
                    "PORTAL_CHECKOUT",
                    checkout.id().toString(),
                    Map.of("eventType", eventType, "reason", "REFERENCE_MISMATCH"));
            return;
        }
        provisioning.complete(
                checkout.id(),
                PortalCheckout.PROVIDER_STRIPE,
                checkout.accountId(),
                "CUSTOMER",
                "CARD",
                PROVIDER + ":" + sessionId,
                "Achat portail Stripe " + checkout.planCode() + " " + checkout.id(),
                "Paiement Stripe " + sessionId,
                "STRIPE_WEBHOOK");
        store.updatePaymentEvent(rowId, checkout.id(), "PROCESSED", eventType, now);
    }

    private void expireCheckout(UUID rowId, String sessionId, String reason, Instant now) {
        Optional<PortalCheckout> found = store.lockCheckoutByProviderSession(PROVIDER, sessionId);
        if (found.isEmpty()) {
            store.updatePaymentEvent(rowId, null, "REJECTED", "Unknown checkout session", now);
            return;
        }
        PortalCheckout checkout = found.get();
        if (checkout.isPending()) {
            if ("FAILED".equals(reason)) {
                store.markCheckoutFailed(checkout.id(), now);
            } else {
                store.markCheckoutCancelled(checkout.id(), now);
            }
            audit.append(
                    "SYSTEM",
                    "stripe-webhook",
                    "PORTAL_CHECKOUT_EXPIRED",
                    "PORTAL_CHECKOUT",
                    checkout.id().toString(),
                    Map.of("reason", reason));
        }
        store.updatePaymentEvent(rowId, checkout.id(), "PROCESSED", reason, now);
    }

    private static boolean amountMatches(JsonNode object, PortalCheckout checkout) {
        JsonNode amount = object.path("amount_total");
        if (!amount.isNumber() || amount.asLong() != checkout.totalMinor()) {
            return false;
        }
        String currency = object.path("currency").asText("").trim().toUpperCase();
        return checkout.currency().equals(currency);
    }

    public record WebhookResult(String outcome, UUID checkoutId) {}
}
