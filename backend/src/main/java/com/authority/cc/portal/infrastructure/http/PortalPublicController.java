package com.authority.cc.portal.infrastructure.http;

import com.authority.cc.billing.application.BillingService;
import com.authority.cc.billing.application.BillingService.PlanView;
import com.authority.cc.billing.application.BillingService.PlansPage;
import com.authority.cc.editions.application.EditionService;
import com.authority.cc.editions.domain.Edition;
import com.authority.cc.marketplace.application.MarketplaceService;
import com.authority.cc.marketplace.application.MarketplaceService.CatalogPage;
import com.authority.cc.portal.application.PortalAccountService;
import com.authority.cc.portal.application.PortalAccountService.PortalAuthResult;
import com.authority.cc.portal.application.PortalAccountService.PortalLoginOutcome;
import com.authority.cc.portal.application.PortalWebhookService;
import com.authority.cc.portal.application.PortalWebhookService.WebhookResult;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Endpoints publics du site marchand : catalogue, inscription/connexion client et webhooks de paiement. */
@RestController
@RequestMapping("/control/v1/public")
public class PortalPublicController {

    private final BillingService billing;
    private final EditionService editions;
    private final MarketplaceService marketplace;
    private final PortalAccountService accounts;
    private final PortalWebhookService webhooks;

    public PortalPublicController(
            BillingService billing,
            EditionService editions,
            MarketplaceService marketplace,
            PortalAccountService accounts,
            PortalWebhookService webhooks) {
        this.billing = billing;
        this.editions = editions;
        this.marketplace = marketplace;
        this.accounts = accounts;
        this.webhooks = webhooks;
    }

    @GetMapping("/catalog")
    public PublicCatalog catalog(
            @RequestParam(required = false) String edition,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) UUID publisherId,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit) {
        PlansPage plansPage = billing.plans(edition, "ACTIVE", null, 100);
        List<PublicPlan> plans = plansPage.items().stream().map(PublicPlan::from).toList();
        List<PublicEdition> activeEditions = editions.list().stream()
                .filter(Edition::isActive)
                .map(e -> new PublicEdition(e.code(), e.label(), e.description(), e.sortOrder()))
                .toList();
        CatalogPage marketplacePage = marketplace.catalog(edition, category, publisherId, cursor, limit);
        return new PublicCatalog(plans, activeEditions, marketplacePage);
    }

    @PostMapping("/auth/register")
    public ResponseEntity<PortalSessionResponse> register(
            @Valid @RequestBody RegisterRequest request,
            HttpServletRequest http,
            HttpServletResponse response) {
        PortalAuthResult result = accounts.register(
                request.companyName(),
                request.displayName(),
                request.email(),
                request.password(),
                clientIp(http),
                http.getHeader(HttpHeaders.USER_AGENT));
        response.addHeader(HttpHeaders.SET_COOKIE, accounts.cookie(result.token(), result.expiresAt()).toString());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(PortalSessionResponse.from(result));
    }

    @PostMapping("/auth/login")
    public ResponseEntity<PortalLoginResponse> login(
            @Valid @RequestBody LoginRequest request,
            HttpServletRequest http,
            HttpServletResponse response) {
        PortalLoginOutcome outcome = accounts.login(
                request.email(), request.password(), clientIp(http), http.getHeader(HttpHeaders.USER_AGENT));
        if (outcome.mfaRequired()) {
            return ResponseEntity.ok(new PortalLoginResponse(
                    true, outcome.mfaToken(), outcome.expiresInSeconds(),
                    null, null, null, null, null, null, null));
        }
        PortalAuthResult result = outcome.session();
        response.addHeader(HttpHeaders.SET_COOKIE, accounts.cookie(result.token(), result.expiresAt()).toString());
        return ResponseEntity.ok(PortalLoginResponse.session(result));
    }

    @PostMapping("/auth/mfa/verify")
    public ResponseEntity<PortalSessionResponse> verifyMfa(
            @Valid @RequestBody MfaVerifyRequest request,
            HttpServletRequest http,
            HttpServletResponse response) {
        PortalAuthResult result = accounts.verifyMfa(
                request.mfaToken(), request.code(), clientIp(http), http.getHeader(HttpHeaders.USER_AGENT));
        response.addHeader(HttpHeaders.SET_COOKIE, accounts.cookie(result.token(), result.expiresAt()).toString());
        return ResponseEntity.ok(PortalSessionResponse.from(result));
    }

    @PostMapping("/auth/logout")
    public ResponseEntity<Void> logout(HttpServletRequest http, HttpServletResponse response) {
        try {
            accounts.logout(http, accounts.authenticate(http));
        } catch (com.authority.cc.shared.error.ApiException e) {
            if (e.status() != HttpStatus.UNAUTHORIZED) {
                throw e;
            }
        }
        response.addHeader(HttpHeaders.SET_COOKIE, accounts.clearCookie().toString());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/webhooks/stripe")
    public WebhookResponse stripeWebhook(
            @RequestBody(required = false) byte[] rawBody,
            @RequestHeader(value = "Stripe-Signature", required = false) String signatureHeader) {
        WebhookResult result = webhooks.handle(rawBody == null ? new byte[0] : rawBody, signatureHeader);
        return new WebhookResponse(result.outcome(), result.checkoutId());
    }

    private static String clientIp(HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        return remote == null ? "unknown" : remote;
    }

    public record PublicPlan(
            UUID id,
            String code,
            String name,
            String editionCode,
            String currency,
            String interval,
            long unitAmountMinor,
            int taxRateBp) {
        static PublicPlan from(PlanView view) {
            return new PublicPlan(
                    view.id(),
                    view.code(),
                    view.name(),
                    view.editionCode(),
                    view.currency(),
                    view.interval(),
                    view.unitAmountMinor(),
                    view.taxRateBp());
        }
    }

    public record PublicEdition(String code, String label, String description, int sortOrder) {}

    public record PublicCatalog(List<PublicPlan> plans, List<PublicEdition> editions, CatalogPage marketplace) {}

    public record RegisterRequest(
            @NotBlank @Size(min = 2, max = 120) String companyName,
            @NotBlank @Size(min = 2, max = 120) String displayName,
            @NotBlank @Size(max = 254) String email,
            @NotBlank @Size(min = 12, max = 200) String password) {}

    public record LoginRequest(@NotBlank @Size(max = 254) String email, @NotBlank @Size(max = 200) String password) {}

    public record MfaVerifyRequest(
            @NotBlank @Size(max = 512) String mfaToken, @NotBlank @Pattern(regexp = "\\d{6}") String code) {}

    public record PortalLoginResponse(
            boolean mfaRequired,
            String mfaToken,
            long expiresInSeconds,
            UUID accountId,
            UUID customerId,
            String companyName,
            String displayName,
            String email,
            String csrfToken,
            Instant expiresAt) {
        static PortalLoginResponse session(PortalAuthResult result) {
            return new PortalLoginResponse(
                    false,
                    null,
                    0,
                    result.account().id(),
                    result.customerId(),
                    result.customerName(),
                    result.account().displayName(),
                    result.account().email(),
                    result.csrfToken(),
                    result.expiresAt());
        }
    }

    public record PortalSessionResponse(
            UUID accountId,
            UUID customerId,
            String companyName,
            String displayName,
            String email,
            String csrfToken,
            Instant expiresAt) {
        static PortalSessionResponse from(PortalAuthResult result) {
            return new PortalSessionResponse(
                    result.account().id(),
                    result.customerId(),
                    result.customerName(),
                    result.account().displayName(),
                    result.account().email(),
                    result.csrfToken(),
                    result.expiresAt());
        }
    }

    public record WebhookResponse(String outcome, UUID checkoutId) {}
}
