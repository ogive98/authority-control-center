package com.authority.cc.marketplace.infrastructure.http;

import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.SessionContext;
import com.authority.cc.identity.application.SessionService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.marketplace.application.MarketplaceService;
import com.authority.cc.marketplace.application.MarketplaceService.CatalogPage;
import com.authority.cc.marketplace.application.MarketplaceService.GrantView;
import com.authority.cc.marketplace.application.MarketplaceService.GrantsPage;
import com.authority.cc.marketplace.application.MarketplaceService.ListingView;
import com.authority.cc.marketplace.application.MarketplaceService.ListingsPage;
import com.authority.cc.marketplace.application.MarketplaceService.PublisherView;
import com.authority.cc.marketplace.application.MarketplaceService.PublishersPage;
import com.authority.cc.marketplace.application.MarketplaceService.VersionView;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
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
@RequestMapping("/control/v1/operator/marketplace")
public class OperatorMarketplaceController {

    private final MarketplaceService marketplace;
    private final SessionService sessions;

    public OperatorMarketplaceController(MarketplaceService marketplace, SessionService sessions) {
        this.marketplace = marketplace;
        this.sessions = sessions;
    }

    @GetMapping("/publishers")
    public PublishersPage publishers(
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return marketplace.publishers(cursor, limit);
    }

    @PostMapping("/publishers")
    public PublisherView createPublisher(
            @Valid @RequestBody CreatePublisherRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return marketplace.createPublisher(
                principal, request.code(), request.name(), request.kind(), request.contactEmail(), request.reason(),
                stepUpCode, idempotencyKey);
    }

    @PostMapping("/publishers/{id}/suspend")
    public PublisherView suspendPublisher(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return marketplace.suspendPublisher(principal, id, request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/publishers/{id}/activate")
    public PublisherView activatePublisher(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return marketplace.activatePublisher(principal, id, request.reason(), stepUpCode, idempotencyKey);
    }

    @GetMapping("/listings")
    public ListingsPage listings(
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) UUID publisherId,
            @RequestParam(required = false) String edition,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return marketplace.listings(category, status, publisherId, edition, cursor, limit);
    }

    @PostMapping("/listings")
    public ListingView createListing(
            @Valid @RequestBody CreateListingRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return marketplace.createListing(
                principal, request.publisherId(), request.code(), request.name(), request.category(), request.summary(),
                request.editionCode(), request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/listings/{id}/withdraw")
    public ListingView withdrawListing(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return marketplace.withdrawListing(principal, id, request.reason(), stepUpCode, idempotencyKey);
    }

    @GetMapping("/listings/{id}/versions")
    public List<VersionView> versions(@PathVariable UUID id, @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return marketplace.versions(id);
    }

    @PostMapping("/listings/{id}/versions")
    public VersionView addVersion(
            @PathVariable UUID id,
            @Valid @RequestBody CreateVersionRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return marketplace.addVersion(
                principal, id, request.version(), request.minAppVersion(), request.maxAppVersion(),
                request.artifactName(), request.artifactSha256(), request.artifactSizeBytes(), request.releaseNotes(),
                request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/versions/{id}/security-review")
    public VersionView securityReview(
            @PathVariable UUID id,
            @Valid @RequestBody SecurityReviewRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return marketplace.securityReview(
                principal, id, request.result(), request.note(), request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/versions/{id}/certification")
    public VersionView certify(
            @PathVariable UUID id,
            @Valid @RequestBody CertificationRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return marketplace.certify(
                principal, id, request.decision(), request.note(), request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/versions/{id}/publish")
    public VersionView publishVersion(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return marketplace.publishVersion(principal, id, request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/versions/{id}/withdraw")
    public VersionView withdrawVersion(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return marketplace.withdrawVersion(principal, id, request.reason(), stepUpCode, idempotencyKey);
    }

    @GetMapping("/catalog")
    public CatalogPage catalog(
            @RequestParam(required = false) String edition,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) UUID publisherId,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return marketplace.catalog(edition, category, publisherId, cursor, limit);
    }

    @GetMapping("/grants")
    public GrantsPage grants(
            @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) UUID listingId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return marketplace.grants(customerId, listingId, status, cursor, limit);
    }

    @PostMapping("/grants")
    public GrantView createGrant(
            @Valid @RequestBody CreateGrantRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return marketplace.createGrant(
                principal, request.listingId(), request.customerId(), request.instanceId(), request.planId(),
                request.expiresAt(), request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/grants/{id}/revoke")
    public GrantView revokeGrant(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return marketplace.revokeGrant(principal, id, request.reason(), stepUpCode, idempotencyKey);
    }

    public record ReasonRequest(@NotBlank @Size(min = 8, max = 500) String reason) {}

    public record CreatePublisherRequest(
            @NotBlank @Size(max = 40) String code,
            @NotBlank @Size(max = 120) String name,
            @NotBlank @Size(max = 20) String kind,
            @Size(max = 254) String contactEmail,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record CreateListingRequest(
            @NotNull UUID publisherId,
            @NotBlank @Size(max = 40) String code,
            @NotBlank @Size(max = 120) String name,
            @NotBlank @Size(max = 20) String category,
            @NotBlank @Size(max = 500) String summary,
            @Size(max = 30) String editionCode,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record CreateVersionRequest(
            @NotBlank @Size(max = 40) String version,
            @NotBlank @Size(max = 40) String minAppVersion,
            @Size(max = 40) String maxAppVersion,
            @NotBlank @Size(max = 120) String artifactName,
            @NotBlank @Size(max = 64) String artifactSha256,
            Long artifactSizeBytes,
            @Size(max = 2000) String releaseNotes,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record SecurityReviewRequest(
            @NotBlank @Size(max = 20) String result,
            @NotBlank @Size(min = 8, max = 500) String note,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record CertificationRequest(
            @NotBlank @Size(max = 20) String decision,
            @NotBlank @Size(min = 8, max = 500) String note,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record CreateGrantRequest(
            @NotNull UUID listingId,
            @NotNull UUID customerId,
            UUID instanceId,
            UUID planId,
            @Size(max = 40) String expiresAt,
            @NotBlank @Size(min = 8, max = 500) String reason) {}
}
