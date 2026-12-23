package com.authority.cc.portal.infrastructure.payment;

import com.authority.cc.portal.domain.PortalCheckout;
import com.authority.cc.shared.error.ApiException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.StringJoiner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Client HTTP minimal de l'API Stripe Checkout (aucune donnée de carte ne transite par le Control Center). */
@Component
public class StripeGateway {

    private static final Logger log = LoggerFactory.getLogger(StripeGateway.class);

    private final ObjectMapper json;
    private final String secretKey;
    private final String apiBase;
    private final String publicUrl;
    private final HttpClient http;

    public StripeGateway(
            ObjectMapper json,
            @Value("${cc.portal.stripe-secret-key:}") String secretKey,
            @Value("${cc.portal.stripe-api-base:https://api.stripe.com}") String apiBase,
            @Value("${cc.portal.public-url:http://localhost:4200}") String publicUrl) {
        this.json = json;
        this.secretKey = secretKey == null ? "" : secretKey.trim();
        this.apiBase = (apiBase == null || apiBase.isBlank() ? "https://api.stripe.com" : apiBase.trim())
                .replaceAll("/+$", "");
        this.publicUrl = (publicUrl == null || publicUrl.isBlank() ? "http://localhost:4200" : publicUrl.trim())
                .replaceAll("/+$", "");
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    public boolean configured() {
        return !secretKey.isBlank();
    }

    public StripeSession createCheckoutSession(PortalCheckout checkout, String customerEmail) {
        if (!configured()) {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "CC.PAYMENT_PROVIDER_DISABLED",
                    "Stripe is not configured on this server");
        }
        Map<String, String> form = new LinkedHashMap<>();
        form.put("mode", "payment");
        form.put("success_url", publicUrl + "/portail?checkout=success&session_id={CHECKOUT_SESSION_ID}");
        form.put("cancel_url", publicUrl + "/portail?checkout=cancel&checkout_id=" + checkout.id());
        form.put("customer_email", customerEmail);
        form.put("client_reference_id", checkout.id().toString());
        form.put("metadata[checkout_id]", checkout.id().toString());
        form.put("line_items[0][quantity]", "1");
        form.put("line_items[0][price_data][currency]", checkout.currency().toLowerCase());
        form.put("line_items[0][price_data][unit_amount]", Long.toString(checkout.totalMinor()));
        form.put(
                "line_items[0][price_data][product_data][name]",
                checkout.planName() + " — " + checkout.editionCode() + " ("
                        + checkout.periodStart() + " → " + checkout.periodEnd() + ")");
        StringJoiner body = new StringJoiner("&");
        form.forEach((key, value) -> body.add(encode(key) + "=" + encode(value)));
        HttpRequest request = HttpRequest.newBuilder(URI.create(apiBase + "/v1/checkout/sessions"))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + secretKey)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Idempotency-Key", checkout.id().toString())
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("Stripe checkout session creation failed with status {}", response.statusCode());
                throw new ApiException(
                        HttpStatus.BAD_GATEWAY,
                        "CC.PAYMENT_PROVIDER_ERROR",
                        "Payment provider rejected the checkout session");
            }
            JsonNode root = json.readTree(response.body());
            String id = root.path("id").asText("");
            String url = root.path("url").asText("");
            if (id.isBlank() || url.isBlank()) {
                log.warn("Stripe checkout session response is missing id or url");
                throw new ApiException(
                        HttpStatus.BAD_GATEWAY,
                        "CC.PAYMENT_PROVIDER_ERROR",
                        "Payment provider returned an invalid checkout session");
            }
            return new StripeSession(id, url);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Stripe checkout session creation failed: {}", e.getClass().getSimpleName());
            throw new ApiException(
                    HttpStatus.BAD_GATEWAY,
                    "CC.PAYMENT_PROVIDER_ERROR",
                    "Payment provider is unavailable");
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    public record StripeSession(String id, String url) {}
}
