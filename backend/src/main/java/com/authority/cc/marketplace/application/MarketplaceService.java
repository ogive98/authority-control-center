package com.authority.cc.marketplace.application;

import com.authority.cc.customers.application.CustomerService;
import com.authority.cc.editions.application.EditionService;
import com.authority.cc.editions.domain.EditionCodes;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.StepUpService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.instances.application.InstanceService;
import com.authority.cc.instances.domain.Installation;
import com.authority.cc.instances.domain.ManagedInstance;
import com.authority.cc.licensing.application.SigningKeyService;
import com.authority.cc.licensing.infrastructure.persistence.SigningKeyStore.SigningKeyRecord;
import com.authority.cc.marketplace.domain.MarketplaceCodes;
import com.authority.cc.marketplace.domain.MarketplaceManifests;
import com.authority.cc.marketplace.infrastructure.persistence.MarketplaceStore;
import com.authority.cc.marketplace.infrastructure.persistence.MarketplaceStore.AgentCatalogRow;
import com.authority.cc.marketplace.infrastructure.persistence.MarketplaceStore.CatalogRow;
import com.authority.cc.marketplace.infrastructure.persistence.MarketplaceStore.GrantRow;
import com.authority.cc.marketplace.infrastructure.persistence.MarketplaceStore.GrantWrite;
import com.authority.cc.marketplace.infrastructure.persistence.MarketplaceStore.ListingRow;
import com.authority.cc.marketplace.infrastructure.persistence.MarketplaceStore.ListingWrite;
import com.authority.cc.marketplace.infrastructure.persistence.MarketplaceStore.PublisherRow;
import com.authority.cc.marketplace.infrastructure.persistence.MarketplaceStore.VersionRow;
import com.authority.cc.marketplace.infrastructure.persistence.MarketplaceStore.VersionWrite;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.error.ApiException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Marketplace & Extension Center (CC-ADR-018) : catalogue d'extensions certifiées, manifestes signés, droits commerciaux. */
@Service
public class MarketplaceService {

    private static final String OP_PUBLISHER_CREATE = "MARKETPLACE_PUBLISHER_CREATE";
    private static final String OP_PUBLISHER_SUSPEND = "MARKETPLACE_PUBLISHER_SUSPEND";
    private static final String OP_PUBLISHER_ACTIVATE = "MARKETPLACE_PUBLISHER_ACTIVATE";
    private static final String OP_LISTING_CREATE = "MARKETPLACE_LISTING_CREATE";
    private static final String OP_LISTING_WITHDRAW = "MARKETPLACE_LISTING_WITHDRAW";
    private static final String OP_VERSION_CREATE = "MARKETPLACE_VERSION_CREATE";
    private static final String OP_SECURITY_REVIEW = "MARKETPLACE_SECURITY_REVIEW";
    private static final String OP_CERTIFY = "MARKETPLACE_CERTIFY";
    private static final String OP_VERSION_PUBLISH = "MARKETPLACE_VERSION_PUBLISH";
    private static final String OP_VERSION_WITHDRAW = "MARKETPLACE_VERSION_WITHDRAW";
    private static final String OP_GRANT_CREATE = "MARKETPLACE_GRANT_CREATE";
    private static final String OP_GRANT_REVOKE = "MARKETPLACE_GRANT_REVOKE";

    private static final String REF_PUBLISHER = "marketplace-publisher:";
    private static final String REF_LISTING = "marketplace-listing:";
    private static final String REF_VERSION = "marketplace-version:";
    private static final String REF_GRANT = "marketplace-grant:";

    private static final int MAX_SUMMARY = 500;
    private static final int MAX_NOTES = 2000;
    private static final int MAX_VERSIONS_PER_LISTING = 100;
    private static final int AGENT_CATALOG_LIMIT = 500;

    private final MarketplaceStore store;
    private final CustomerService customers;
    private final InstanceService instances;
    private final EditionService editions;
    private final SigningKeyService signingKeys;
    private final StepUpService stepUp;
    private final OperationService operations;
    private final AuditService audit;
    private final ObjectMapper json;

    public MarketplaceService(
            MarketplaceStore store,
            CustomerService customers,
            InstanceService instances,
            EditionService editions,
            SigningKeyService signingKeys,
            StepUpService stepUp,
            OperationService operations,
            AuditService audit,
            ObjectMapper json) {
        this.store = store;
        this.customers = customers;
        this.instances = instances;
        this.editions = editions;
        this.signingKeys = signingKeys;
        this.stepUp = stepUp;
        this.operations = operations;
        this.audit = audit;
        this.json = json;
    }

    // ---- Éditeurs ----

    public PublishersPage publishers(String rawCursor, int limit) {
        CursorKey cursor = parseCursor(rawCursor);
        int bounded = Math.max(1, Math.min(limit, 100));
        List<PublisherRow> rows = store.listPublishers(
                cursor == null ? null : cursor.at(), cursor == null ? null : cursor.id(), bounded + 1);
        boolean hasMore = rows.size() > bounded;
        List<PublisherRow> page = hasMore ? rows.subList(0, bounded) : rows;
        String next = hasMore
                ? formatCursor(page.get(page.size() - 1).createdAt(), page.get(page.size() - 1).id())
                : null;
        return new PublishersPage(page.stream().map(MarketplaceService::toPublisherView).toList(), next);
    }

    @Transactional
    public PublisherView createPublisher(
            OperatorPrincipal principal,
            String rawCode,
            String rawName,
            String rawKind,
            String rawContactEmail,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_PUBLISHER_CREATE, REF_PUBLISHER);
        if (replay.isPresent()) {
            return toPublisherView(requirePublisher(replay.get()));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        String code = normalizeCode(rawCode);
        if (!MarketplaceCodes.isValidCode(code)) {
            throw invalid("Publisher code must match [a-z][a-z0-9-]{1,39}");
        }
        String name = requireName(rawName, "publisher name");
        String kind = normalizeChoice(rawKind, MarketplaceCodes.PUBLISHER_KINDS, "Publisher kind must be OFFICIAL or PARTNER");
        String contactEmail = trimToNull(rawContactEmail);
        if (contactEmail != null && (contactEmail.length() > 254 || !MarketplaceCodes.EMAIL.matcher(contactEmail).matches())) {
            throw invalid("Invalid contact email");
        }
        if (store.publisherCodeExists(code)) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Publisher code already exists");
        }
        Instant now = now();
        PublisherRow row = new PublisherRow(
                UUID.randomUUID(), code, name, kind, contactEmail, "ACTIVE", now, principal.operatorId(), null, null);
        store.insertPublisher(row);
        var operation = operations.record(
                OP_PUBLISHER_CREATE, "MARKETPLACE_PUBLISHER", row.id().toString(), principal.operatorId(), reason, "L1", key,
                REF_PUBLISHER + row.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "MARKETPLACE_PUBLISHER_CREATED", "MARKETPLACE_PUBLISHER",
                row.id().toString(), Map.of("operationId", operation.id().toString(), "code", row.code(), "kind", kind));
        return toPublisherView(row);
    }

    @Transactional
    public PublisherView suspendPublisher(
            OperatorPrincipal principal, UUID id, String rawReason, String stepUpCode, String idempotencyKey) {
        return changePublisherStatus(principal, id, "SUSPENDED", rawReason, stepUpCode, idempotencyKey);
    }

    @Transactional
    public PublisherView activatePublisher(
            OperatorPrincipal principal, UUID id, String rawReason, String stepUpCode, String idempotencyKey) {
        return changePublisherStatus(principal, id, "ACTIVE", rawReason, stepUpCode, idempotencyKey);
    }

    private PublisherView changePublisherStatus(
            OperatorPrincipal principal,
            UUID id,
            String target,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        boolean suspend = "SUSPENDED".equals(target);
        String opType = suspend ? OP_PUBLISHER_SUSPEND : OP_PUBLISHER_ACTIVATE;
        Optional<UUID> replay = replayId(key, opType, REF_PUBLISHER);
        if (replay.isPresent()) {
            return toPublisherView(requirePublisher(replay.get()));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        PublisherRow publisher = requirePublisher(id);
        if (target.equals(publisher.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Publisher already has this status");
        }
        Instant now = now();
        if (store.updatePublisherStatus(publisher.id(), publisher.status(), target, now, suspend ? reason : null) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Publisher status changed concurrently");
        }
        PublisherRow updated = requirePublisher(publisher.id());
        var operation = operations.record(
                opType, "MARKETPLACE_PUBLISHER", updated.id().toString(), principal.operatorId(), reason, "L2", key,
                REF_PUBLISHER + updated.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(),
                suspend ? "MARKETPLACE_PUBLISHER_SUSPENDED" : "MARKETPLACE_PUBLISHER_ACTIVATED",
                "MARKETPLACE_PUBLISHER", updated.id().toString(),
                Map.of("operationId", operation.id().toString(), "code", updated.code()));
        return toPublisherView(updated);
    }

    // ---- Fiches ----

    public ListingsPage listings(
            String rawCategory, String rawStatus, UUID publisherId, String rawEdition, String rawCursor, int limit) {
        String category = normalizeChoice(rawCategory, MarketplaceCodes.CATEGORIES, "Unknown category");
        String status = normalizeChoice(rawStatus, MarketplaceCodes.LISTING_STATUSES, "Unknown listing status");
        String edition = normalizeEdition(rawEdition);
        CursorKey cursor = parseCursor(rawCursor);
        int bounded = Math.max(1, Math.min(limit, 100));
        List<ListingRow> rows = store.listListings(
                category, status, publisherId, edition,
                cursor == null ? null : cursor.at(), cursor == null ? null : cursor.id(), bounded + 1);
        boolean hasMore = rows.size() > bounded;
        List<ListingRow> page = hasMore ? rows.subList(0, bounded) : rows;
        String next = hasMore
                ? formatCursor(page.get(page.size() - 1).createdAt(), page.get(page.size() - 1).id())
                : null;
        return new ListingsPage(page.stream().map(MarketplaceService::toListingView).toList(), next);
    }

    @Transactional
    public ListingView createListing(
            OperatorPrincipal principal,
            UUID publisherId,
            String rawCode,
            String rawName,
            String rawCategory,
            String rawSummary,
            String rawEditionCode,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_LISTING_CREATE, REF_LISTING);
        if (replay.isPresent()) {
            return toListingView(requireListing(replay.get()));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        PublisherRow publisher = requirePublisher(publisherId);
        if (!"ACTIVE".equals(publisher.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Publisher is suspended");
        }
        String code = normalizeCode(rawCode);
        if (!MarketplaceCodes.isValidCode(code)) {
            throw invalid("Listing code must match [a-z][a-z0-9-]{1,39}");
        }
        String name = requireName(rawName, "listing name");
        String category = normalizeChoice(rawCategory, MarketplaceCodes.CATEGORIES, "Unknown category");
        String summary = trimToNull(rawSummary);
        if (summary == null || summary.length() > MAX_SUMMARY) {
            throw invalid("Summary is required (500 characters max)");
        }
        String editionCode = normalizeEdition(rawEditionCode);
        if (editionCode != null) {
            if (!EditionCodes.isValid(editionCode)) {
                throw invalid("Edition code must match [a-z][a-z0-9-]{1,29}");
            }
            editions.requireActive(editionCode);
        }
        if (store.listingCodeExists(code)) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Listing code already exists");
        }
        Instant now = now();
        ListingWrite write = new ListingWrite(
                UUID.randomUUID(), publisher.id(), code, name, category, summary, editionCode, now, principal.operatorId());
        store.insertListing(write);
        ListingRow created = requireListing(write.id());
        var operation = operations.record(
                OP_LISTING_CREATE, "MARKETPLACE_LISTING", created.id().toString(), principal.operatorId(), reason, "L1",
                key, REF_LISTING + created.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "MARKETPLACE_LISTING_CREATED", "MARKETPLACE_LISTING",
                created.id().toString(),
                Map.of("operationId", operation.id().toString(), "code", created.code(), "category", created.category()));
        return toListingView(created);
    }

    @Transactional
    public ListingView withdrawListing(
            OperatorPrincipal principal, UUID id, String rawReason, String stepUpCode, String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_LISTING_WITHDRAW, REF_LISTING);
        if (replay.isPresent()) {
            return toListingView(requireListing(replay.get()));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        ListingRow listing = requireListing(id);
        if ("WITHDRAWN".equals(listing.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Listing is already withdrawn");
        }
        Instant now = now();
        if (store.withdrawListing(listing.id(), now, reason) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Listing is already withdrawn");
        }
        ListingRow withdrawn = requireListing(listing.id());
        var operation = operations.record(
                OP_LISTING_WITHDRAW, "MARKETPLACE_LISTING", withdrawn.id().toString(), principal.operatorId(), reason,
                "L2", key, REF_LISTING + withdrawn.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "MARKETPLACE_LISTING_WITHDRAWN", "MARKETPLACE_LISTING",
                withdrawn.id().toString(),
                Map.of("operationId", operation.id().toString(), "code", withdrawn.code()));
        return toListingView(withdrawn);
    }

    // ---- Versions ----

    public List<VersionView> versions(UUID listingId) {
        requireListing(listingId);
        return store.listVersions(listingId, MAX_VERSIONS_PER_LISTING).stream()
                .map(this::toVersionView)
                .toList();
    }

    @Transactional
    public VersionView addVersion(
            OperatorPrincipal principal,
            UUID listingId,
            String rawVersion,
            String rawMinAppVersion,
            String rawMaxAppVersion,
            String rawArtifactName,
            String rawArtifactSha256,
            Long artifactSizeBytes,
            String rawReleaseNotes,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_VERSION_CREATE, REF_VERSION);
        if (replay.isPresent()) {
            return toVersionView(requireVersion(replay.get()));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        ListingRow listing = requireListing(listingId);
        if ("WITHDRAWN".equals(listing.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Listing is withdrawn");
        }
        if (!"ACTIVE".equals(listing.publisherStatus())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Publisher is suspended");
        }
        String version = trimToNull(rawVersion);
        if (!MarketplaceCodes.isValidVersion(version)) {
            throw invalid("Version must be semver (major.minor.patch[-prerelease])");
        }
        String minAppVersion = trimToNull(rawMinAppVersion);
        if (!MarketplaceCodes.isValidVersion(minAppVersion)) {
            throw invalid("minAppVersion must be semver");
        }
        String maxAppVersion = trimToNull(rawMaxAppVersion);
        if (maxAppVersion != null) {
            if (!MarketplaceCodes.isValidVersion(maxAppVersion)) {
                throw invalid("maxAppVersion must be semver");
            }
            if (MarketplaceCodes.compareVersions(maxAppVersion, minAppVersion) < 0) {
                throw invalid("maxAppVersion must be greater than or equal to minAppVersion");
            }
        }
        String artifactName = trimToNull(rawArtifactName);
        if (artifactName == null || !MarketplaceCodes.ARTIFACT.matcher(artifactName).matches()) {
            throw invalid("Invalid artifact name");
        }
        String artifactSha256 = MarketplaceCodes.normalizeHex(rawArtifactSha256);
        if (artifactSha256 == null || !MarketplaceCodes.SHA256.matcher(artifactSha256).matches()) {
            throw invalid("artifactSha256 must be 64 hexadecimal characters");
        }
        if (artifactSizeBytes != null
                && (artifactSizeBytes < 0 || artifactSizeBytes > MarketplaceCodes.MAX_ARTIFACT_SIZE_BYTES)) {
            throw invalid("Invalid artifact size");
        }
        String releaseNotes = trimToNull(rawReleaseNotes);
        if (releaseNotes != null && releaseNotes.length() > MAX_NOTES) {
            throw invalid("Release notes are too long (2000 characters max)");
        }
        if (store.versionExists(listing.id(), version)) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Version already exists for this listing");
        }
        Instant now = now();
        VersionWrite write = new VersionWrite(
                UUID.randomUUID(), listing.id(), version, minAppVersion, maxAppVersion, artifactName, artifactSha256,
                artifactSizeBytes, releaseNotes, now, principal.operatorId());
        store.insertVersion(write);
        VersionRow created = requireVersion(write.id());
        var operation = operations.record(
                OP_VERSION_CREATE, "MARKETPLACE_VERSION", created.id().toString(), principal.operatorId(), reason, "L1",
                key, REF_VERSION + created.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "MARKETPLACE_VERSION_CREATED", "MARKETPLACE_VERSION",
                created.id().toString(),
                Map.of("operationId", operation.id().toString(), "listing", listing.code(), "version", created.version()));
        return toVersionView(created);
    }

    @Transactional
    public VersionView securityReview(
            OperatorPrincipal principal,
            UUID versionId,
            String rawResult,
            String rawNote,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_SECURITY_REVIEW, REF_VERSION);
        if (replay.isPresent()) {
            return toVersionView(requireVersion(replay.get()));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        String result = normalizeChoice(rawResult, MarketplaceCodes.REVIEW_RESULTS, "Security review result must be PASSED or FAILED");
        String note = requireNote(rawNote);
        VersionRow version = requireVersion(versionId);
        if (!"DRAFT".equals(version.status()) || !"PENDING".equals(version.securityReviewStatus())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Security review already recorded or version not draft");
        }
        Instant now = now();
        if (store.markSecurityReviewed(version.id(), result, note, now, principal.operatorId()) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Security review already recorded");
        }
        VersionRow reviewed = requireVersion(version.id());
        var operation = operations.record(
                OP_SECURITY_REVIEW, "MARKETPLACE_VERSION", reviewed.id().toString(), principal.operatorId(), reason, "L1",
                key, REF_VERSION + reviewed.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "MARKETPLACE_SECURITY_REVIEWED", "MARKETPLACE_VERSION",
                reviewed.id().toString(),
                Map.of("operationId", operation.id().toString(), "version", reviewed.version(), "result", result));
        return toVersionView(reviewed);
    }

    @Transactional
    public VersionView certify(
            OperatorPrincipal principal,
            UUID versionId,
            String rawDecision,
            String rawNote,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_CERTIFY, REF_VERSION);
        if (replay.isPresent()) {
            return toVersionView(requireVersion(replay.get()));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        String decision = normalizeChoice(
                rawDecision, MarketplaceCodes.CERTIFICATION_DECISIONS, "Certification decision must be CERTIFIED or REJECTED");
        String note = requireNote(rawNote);
        VersionRow version = requireVersion(versionId);
        if (!"DRAFT".equals(version.status()) || !"PENDING".equals(version.certificationStatus())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Certification already decided or version not draft");
        }
        if ("CERTIFIED".equals(decision) && !"PASSED".equals(version.securityReviewStatus())) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Security review must be PASSED before certification");
        }
        Instant now = now();
        if (store.markCertified(version.id(), decision, note, now, principal.operatorId()) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Certification already decided");
        }
        VersionRow decided = requireVersion(version.id());
        var operation = operations.record(
                OP_CERTIFY, "MARKETPLACE_VERSION", decided.id().toString(), principal.operatorId(), reason, "L2", key,
                REF_VERSION + decided.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "MARKETPLACE_VERSION_CERTIFIED", "MARKETPLACE_VERSION",
                decided.id().toString(),
                Map.of("operationId", operation.id().toString(), "version", decided.version(), "decision", decision));
        return toVersionView(decided);
    }

    @Transactional
    public VersionView publishVersion(
            OperatorPrincipal principal, UUID versionId, String rawReason, String stepUpCode, String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_VERSION_PUBLISH, REF_VERSION);
        if (replay.isPresent()) {
            return toVersionView(requireVersion(replay.get()));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        VersionRow version = requireVersion(versionId);
        ListingRow listing = requireListing(version.listingId());
        if (!"DRAFT".equals(version.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Version is not a draft");
        }
        if (!"PASSED".equals(version.securityReviewStatus()) || !"CERTIFIED".equals(version.certificationStatus())) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Version must pass security review and be certified before publication");
        }
        if ("WITHDRAWN".equals(listing.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Listing is withdrawn");
        }
        if (!"ACTIVE".equals(listing.publisherStatus())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Publisher is suspended");
        }
        Instant now = now();
        SigningKeyRecord signingKey = signingKeys.current();
        Map<String, Object> payload = MarketplaceManifests.payload(
                listing.code(), listing.name(), listing.category(), listing.publisherCode(), listing.publisherKind(),
                version.version(), version.minAppVersion(), version.maxAppVersion(), version.artifactName(),
                version.artifactSha256(), version.artifactSizeBytes(), version.releaseNotes(), listing.editionCode(), now);
        MarketplaceManifests.Signed signed = MarketplaceManifests.sign(
                payload, signingKey.keyId(), Ed25519Keys.decodePrivateKey(signingKey.privateKey()));
        String documentJson = json.writeValueAsString(signed.document());
        if (store.markVersionPublished(version.id(), signingKey.keyId(), documentJson, signed.documentHash(), now) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Version is not publishable");
        }
        if ("DRAFT".equals(listing.status())) {
            store.markListingPublished(listing.id(), now);
        }
        VersionRow published = requireVersion(version.id());
        var operation = operations.record(
                OP_VERSION_PUBLISH, "MARKETPLACE_VERSION", published.id().toString(), principal.operatorId(), reason,
                "L2", key, REF_VERSION + published.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "MARKETPLACE_VERSION_PUBLISHED", "MARKETPLACE_VERSION",
                published.id().toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "listing", listing.code(),
                        "version", published.version(),
                        "keyId", signingKey.keyId(),
                        "documentHash", signed.documentHash()));
        return toVersionView(published);
    }

    @Transactional
    public VersionView withdrawVersion(
            OperatorPrincipal principal, UUID versionId, String rawReason, String stepUpCode, String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_VERSION_WITHDRAW, REF_VERSION);
        if (replay.isPresent()) {
            return toVersionView(requireVersion(replay.get()));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        VersionRow version = requireVersion(versionId);
        if (!"PUBLISHED".equals(version.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Version is not published");
        }
        Instant now = now();
        if (store.markVersionWithdrawn(version.id(), now, reason) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Version is not published");
        }
        VersionRow withdrawn = requireVersion(version.id());
        var operation = operations.record(
                OP_VERSION_WITHDRAW, "MARKETPLACE_VERSION", withdrawn.id().toString(), principal.operatorId(), reason,
                "L2", key, REF_VERSION + withdrawn.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "MARKETPLACE_VERSION_WITHDRAWN", "MARKETPLACE_VERSION",
                withdrawn.id().toString(),
                Map.of("operationId", operation.id().toString(), "version", withdrawn.version()));
        return toVersionView(withdrawn);
    }

    // ---- Catalogue opérateur ----

    public CatalogPage catalog(
            String rawEdition, String rawCategory, UUID publisherId, String rawCursor, int limit) {
        String edition = normalizeEdition(rawEdition);
        String category = normalizeChoice(rawCategory, MarketplaceCodes.CATEGORIES, "Unknown category");
        CursorKey cursor = parseCursor(rawCursor);
        int bounded = Math.max(1, Math.min(limit, 100));
        List<CatalogRow> rows = store.listCatalog(
                edition, category, publisherId,
                cursor == null ? null : cursor.at(), cursor == null ? null : cursor.id(), bounded + 1);
        boolean hasMore = rows.size() > bounded;
        List<CatalogRow> page = hasMore ? rows.subList(0, bounded) : rows;
        String next = hasMore
                ? formatCursor(page.get(page.size() - 1).listing().publishedAt(), page.get(page.size() - 1).listing().id())
                : null;
        return new CatalogPage(page.stream().map(this::toCatalogView).toList(), next);
    }

    // ---- Agent : distribution signée ----

    public AgentCatalog agentCatalog(Installation installation, String rawCategory, String rawAppVersion) {
        String category = normalizeChoice(rawCategory, MarketplaceCodes.CATEGORIES, "Unknown category");
        String appVersion = trimToNull(rawAppVersion);
        if (appVersion != null && !MarketplaceCodes.isValidVersion(appVersion)) {
            throw invalid("appVersion must be semver");
        }
        ManagedInstance instance = instances.require(installation.instanceId());
        Instant now = now();
        List<AgentCatalogRow> rows = store.listGrantedPublished(
                instance.customerId(), instance.id(), instance.editionCode(), category, now, AGENT_CATALOG_LIMIT);
        Map<UUID, AgentItem> selected = new LinkedHashMap<>();
        for (AgentCatalogRow row : rows) {
            UUID listingId = row.listing().id();
            if (selected.containsKey(listingId)) {
                continue;
            }
            if (appVersion != null
                    && !MarketplaceCodes.isCompatible(row.version().minAppVersion(), row.version().maxAppVersion(), appVersion)) {
                continue;
            }
            selected.put(listingId, toAgentItem(row));
        }
        List<AgentItem> items = new ArrayList<>(selected.values());
        audit.append(
                "AGENT", installation.id().toString(), "MARKETPLACE_PULLED", "INSTALLATION", installation.id().toString(),
                Map.of("edition", instance.editionCode(), "count", Integer.toString(items.size())));
        return new AgentCatalog(instance.editionCode(), now, items);
    }

    // ---- Droits commerciaux ----

    public GrantsPage grants(UUID customerId, UUID listingId, String rawStatus, String rawCursor, int limit) {
        String status = normalizeChoice(rawStatus, MarketplaceCodes.GRANT_STATUSES, "Unknown grant status");
        CursorKey cursor = parseCursor(rawCursor);
        int bounded = Math.max(1, Math.min(limit, 100));
        List<GrantRow> rows = store.listGrants(
                customerId, listingId, status,
                cursor == null ? null : cursor.at(), cursor == null ? null : cursor.id(), bounded + 1);
        boolean hasMore = rows.size() > bounded;
        List<GrantRow> page = hasMore ? rows.subList(0, bounded) : rows;
        String next = hasMore
                ? formatCursor(page.get(page.size() - 1).grantedAt(), page.get(page.size() - 1).id())
                : null;
        return new GrantsPage(page.stream().map(MarketplaceService::toGrantView).toList(), next);
    }

    @Transactional
    public GrantView createGrant(
            OperatorPrincipal principal,
            UUID listingId,
            UUID customerId,
            UUID instanceId,
            UUID planId,
            String rawExpiresAt,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_GRANT_CREATE, REF_GRANT);
        if (replay.isPresent()) {
            return toGrantView(requireGrant(replay.get()));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        ListingRow listing = requireListing(listingId);
        if (!"PUBLISHED".equals(listing.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Grant requires a published listing");
        }
        customers.require(customerId);
        if (instanceId != null) {
            ManagedInstance instance = instances.require(instanceId);
            if (!instance.customerId().equals(customerId)) {
                throw invalid("Instance does not belong to customer");
            }
        }
        if (planId != null && !store.planExists(planId)) {
            throw invalid("Billing plan not found");
        }
        Instant now = now();
        Instant expiresAt = null;
        if (rawExpiresAt != null && !rawExpiresAt.isBlank()) {
            try {
                expiresAt = Instant.parse(rawExpiresAt.trim());
            } catch (RuntimeException e) {
                throw invalid("expiresAt must be an ISO-8601 instant");
            }
            if (!expiresAt.isAfter(now)) {
                throw invalid("expiresAt must be in the future");
            }
        }
        if (store.activeGrantExists(listing.id(), customerId, instanceId)) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "An active grant already exists for this scope");
        }
        GrantWrite write = new GrantWrite(
                UUID.randomUUID(), listing.id(), customerId, instanceId, planId, now, principal.operatorId(), expiresAt);
        store.insertGrant(write);
        GrantRow created = requireGrant(write.id());
        var operation = operations.record(
                OP_GRANT_CREATE, "MARKETPLACE_GRANT", created.id().toString(), principal.operatorId(), reason, "L2", key,
                REF_GRANT + created.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "MARKETPLACE_GRANT_CREATED", "MARKETPLACE_GRANT",
                created.id().toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "listing", created.listingCode(),
                        "customerId", created.customerId().toString()));
        return toGrantView(created);
    }

    @Transactional
    public GrantView revokeGrant(
            OperatorPrincipal principal, UUID id, String rawReason, String stepUpCode, String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_GRANT_REVOKE, REF_GRANT);
        if (replay.isPresent()) {
            return toGrantView(requireGrant(replay.get()));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        GrantRow grant = requireGrant(id);
        if (!"ACTIVE".equals(grant.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Grant is already revoked");
        }
        Instant now = now();
        if (store.revokeGrant(grant.id(), now, reason) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Grant is already revoked");
        }
        GrantRow revoked = requireGrant(grant.id());
        var operation = operations.record(
                OP_GRANT_REVOKE, "MARKETPLACE_GRANT", revoked.id().toString(), principal.operatorId(), reason, "L2", key,
                REF_GRANT + revoked.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "MARKETPLACE_GRANT_REVOKED", "MARKETPLACE_GRANT",
                revoked.id().toString(),
                Map.of("operationId", operation.id().toString(), "listing", revoked.listingCode()));
        return toGrantView(revoked);
    }

    // ---- Chargement et mapping ----

    private PublisherRow requirePublisher(UUID id) {
        return store.findPublisherById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Publisher not found"));
    }

    private ListingRow requireListing(UUID id) {
        return store.findListingById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Listing not found"));
    }

    private VersionRow requireVersion(UUID id) {
        return store.findVersionById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Version not found"));
    }

    private GrantRow requireGrant(UUID id) {
        return store.findGrantById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Grant not found"));
    }

    private JsonNode parseDocument(String raw) {
        if (raw == null) {
            return null;
        }
        return json.readTree(raw);
    }

    private static PublisherView toPublisherView(PublisherRow p) {
        return new PublisherView(
                p.id(), p.code(), p.name(), p.kind(), p.contactEmail(), p.status(), p.createdAt(), p.createdBy(),
                p.suspendedAt(), p.suspendedReason());
    }

    private static ListingView toListingView(ListingRow l) {
        return new ListingView(
                l.id(), l.publisherId(), l.publisherCode(), l.publisherName(), l.publisherStatus(), l.publisherKind(),
                l.code(), l.name(), l.category(), l.summary(), l.editionCode(), l.status(), l.createdAt(), l.createdBy(),
                l.publishedAt(), l.withdrawnAt(), l.withdrawnReason());
    }

    private VersionView toVersionView(VersionRow v) {
        return new VersionView(
                v.id(), v.listingId(), v.version(), v.minAppVersion(), v.maxAppVersion(), v.artifactName(),
                v.artifactSha256(), v.artifactSizeBytes(), v.releaseNotes(), v.securityReviewStatus(),
                v.securityReviewNote(), v.securityReviewedAt(), v.securityReviewedBy(), v.certificationStatus(),
                v.certificationNote(), v.certifiedAt(), v.certifiedBy(), v.status(), v.createdAt(), v.createdBy(),
                v.publishedAt(), v.withdrawnAt(), v.withdrawnReason(), parseDocument(v.document()), v.documentHash(),
                v.keyId());
    }

    private static GrantView toGrantView(GrantRow g) {
        return new GrantView(
                g.id(), g.listingId(), g.listingCode(), g.listingName(), g.customerId(), g.instanceId(), g.planId(),
                g.status(), g.grantedAt(), g.grantedBy(), g.expiresAt(), g.revokedAt(), g.revokedReason());
    }

    private CatalogItem toCatalogView(CatalogRow row) {
        ListingRow l = row.listing();
        MarketplaceStore.CatalogVersion v = row.version();
        return new CatalogItem(
                l.id(), l.code(), l.name(), l.category(), l.summary(), l.editionCode(), l.publisherId(),
                l.publisherCode(), l.publisherName(), l.publisherKind(), l.publishedAt(),
                new CatalogVersionView(
                        v.id(), v.version(), v.minAppVersion(), v.maxAppVersion(), v.artifactName(), v.artifactSha256(),
                        v.artifactSizeBytes(), v.releaseNotes(), v.publishedAt(), v.keyId(), v.documentHash(),
                        parseDocument(v.document())));
    }

    private AgentItem toAgentItem(AgentCatalogRow row) {
        ListingRow l = row.listing();
        MarketplaceStore.CatalogVersion v = row.version();
        return new AgentItem(
                l.id(), l.code(), l.name(), l.category(), l.summary(), l.editionCode(), l.publisherCode(),
                l.publisherKind(), v.id(), v.version(), v.minAppVersion(), v.maxAppVersion(), v.artifactName(),
                v.artifactSha256(), v.artifactSizeBytes(), v.releaseNotes(), v.publishedAt(), v.keyId(),
                v.documentHash(), parseMap(v.document()));
    }

    private Map<String, Object> parseMap(String raw) {
        if (raw == null) {
            return null;
        }
        return json.readValue(raw, new TypeReference<LinkedHashMap<String, Object>>() {});
    }

    // ---- Validation et idempotence ----

    private static String normalizeCode(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }

    private static String normalizeEdition(String raw) {
        return raw == null || raw.isBlank() ? null : EditionCodes.normalize(raw);
    }

    private static String normalizeChoice(String raw, List<String> allowed, String message) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(value)) {
            throw invalid(message);
        }
        return value;
    }

    private static String requireName(String raw, String label) {
        String name = raw == null ? "" : raw.trim();
        if (!MarketplaceCodes.isValidName(name)) {
            throw invalid("Invalid " + label);
        }
        return name;
    }

    private static String requireNote(String raw) {
        String note = raw == null ? "" : raw.trim();
        if (note.length() < 8 || note.length() > 500) {
            throw invalid("note must contain 8 to 500 characters");
        }
        return note;
    }

    private static String requireReason(String raw) {
        String reason = raw == null ? "" : raw.trim();
        if (reason.length() < 8 || reason.length() > 500) {
            throw invalid("reason must contain 8 to 500 characters");
        }
        return reason;
    }

    private static String trimToNull(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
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

    private Optional<UUID> replayId(String key, String expectedType, String refPrefix) {
        var existing = operations.findByIdempotencyKey(key);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        if (!expectedType.equals(existing.get().operationType())) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotency key already used for another operation");
        }
        String reference = existing.get().resultReference();
        if (reference == null || !reference.startsWith(refPrefix)) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotent operation result is unavailable");
        }
        try {
            return Optional.of(UUID.fromString(reference.substring(refPrefix.length())));
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotent operation result is unavailable");
        }
    }

    private static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", detail);
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    // ---- Curseur composite ----

    private static String formatCursor(Instant at, UUID id) {
        return at + "|" + id;
    }

    private static CursorKey parseCursor(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String cursor = raw.trim();
        int sep = cursor.lastIndexOf('|');
        if (sep <= 0 || sep == cursor.length() - 1) {
            throw invalid("Invalid cursor");
        }
        try {
            return new CursorKey(Instant.parse(cursor.substring(0, sep)), UUID.fromString(cursor.substring(sep + 1)));
        } catch (RuntimeException e) {
            throw invalid("Invalid cursor");
        }
    }

    private record CursorKey(Instant at, UUID id) {}

    // ---- Contrats de vue ----

    public record PublishersPage(List<PublisherView> items, String nextCursor) {}

    public record ListingsPage(List<ListingView> items, String nextCursor) {}

    public record GrantsPage(List<GrantView> items, String nextCursor) {}

    public record CatalogPage(List<CatalogItem> items, String nextCursor) {}

    public record PublisherView(
            UUID id,
            String code,
            String name,
            String kind,
            String contactEmail,
            String status,
            Instant createdAt,
            UUID createdBy,
            Instant suspendedAt,
            String suspendedReason) {}

    public record ListingView(
            UUID id,
            UUID publisherId,
            String publisherCode,
            String publisherName,
            String publisherStatus,
            String publisherKind,
            String code,
            String name,
            String category,
            String summary,
            String editionCode,
            String status,
            Instant createdAt,
            UUID createdBy,
            Instant publishedAt,
            Instant withdrawnAt,
            String withdrawnReason) {}

    public record VersionView(
            UUID id,
            UUID listingId,
            String version,
            String minAppVersion,
            String maxAppVersion,
            String artifactName,
            String artifactSha256,
            Long artifactSizeBytes,
            String releaseNotes,
            String securityReviewStatus,
            String securityReviewNote,
            Instant securityReviewedAt,
            UUID securityReviewedBy,
            String certificationStatus,
            String certificationNote,
            Instant certifiedAt,
            UUID certifiedBy,
            String status,
            Instant createdAt,
            UUID createdBy,
            Instant publishedAt,
            Instant withdrawnAt,
            String withdrawnReason,
            JsonNode document,
            String documentHash,
            String keyId) {}

    public record GrantView(
            UUID id,
            UUID listingId,
            String listingCode,
            String listingName,
            UUID customerId,
            UUID instanceId,
            UUID planId,
            String status,
            Instant grantedAt,
            UUID grantedBy,
            Instant expiresAt,
            Instant revokedAt,
            String revokedReason) {}

    public record CatalogVersionView(
            UUID id,
            String version,
            String minAppVersion,
            String maxAppVersion,
            String artifactName,
            String artifactSha256,
            Long artifactSizeBytes,
            String releaseNotes,
            Instant publishedAt,
            String keyId,
            String documentHash,
            JsonNode document) {}

    public record CatalogItem(
            UUID listingId,
            String code,
            String name,
            String category,
            String summary,
            String editionCode,
            UUID publisherId,
            String publisherCode,
            String publisherName,
            String publisherKind,
            Instant listingPublishedAt,
            CatalogVersionView version) {}

    public record AgentItem(
            UUID listingId,
            String code,
            String name,
            String category,
            String summary,
            String editionCode,
            String publisherCode,
            String publisherKind,
            UUID versionId,
            String version,
            String minAppVersion,
            String maxAppVersion,
            String artifactName,
            String artifactSha256,
            Long artifactSizeBytes,
            String releaseNotes,
            Instant publishedAt,
            String keyId,
            String documentHash,
            Map<String, Object> document) {}

    public record AgentCatalog(String edition, Instant generatedAt, List<AgentItem> items) {}
}
