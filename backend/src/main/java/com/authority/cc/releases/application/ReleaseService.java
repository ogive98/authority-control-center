package com.authority.cc.releases.application;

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
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.releases.domain.ReleaseManifest;
import com.authority.cc.releases.domain.ReleaseManifests;
import com.authority.cc.releases.domain.ReleaseManifests.ArtifactDraft;
import com.authority.cc.releases.infrastructure.persistence.ReleaseStore;
import com.authority.cc.releases.infrastructure.persistence.ReleaseStore.EventRecord;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.crypto.CanonicalJson;
import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.error.ApiException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReleaseService {

    private static final String OP_PUBLISH = "RELEASE_PUBLISH";
    private static final String OP_REVOKE = "RELEASE_REVOKE";
    private static final String REF_PREFIX = "release:";
    private static final Set<String> STATUSES = Set.of("PUBLISHED", "REVOKED");

    private final ReleaseStore store;
    private final InstanceService instances;
    private final EditionService editions;
    private final SigningKeyService signingKeys;
    private final StepUpService stepUp;
    private final OperationService operations;
    private final AuditService audit;

    public ReleaseService(
            ReleaseStore store,
            InstanceService instances,
            EditionService editions,
            SigningKeyService signingKeys,
            StepUpService stepUp,
            OperationService operations,
            AuditService audit) {
        this.store = store;
        this.instances = instances;
        this.editions = editions;
        this.signingKeys = signingKeys;
        this.stepUp = stepUp;
        this.operations = operations;
        this.audit = audit;
    }

    @Transactional
    public ReleaseManifest publish(
            OperatorPrincipal principal,
            String rawEdition,
            String rawVersion,
            String rawChannel,
            String rawMinSupported,
            String rawNotes,
            List<ArtifactDraft> rawArtifacts,
            String reason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<ReleaseManifest> replay = replay(key, OP_PUBLISH);
        if (replay.isPresent()) {
            return replay.get();
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        ReleaseManifests.Draft draft;
        try {
            draft = ReleaseManifests.normalize(
                    rawEdition, rawVersion, rawChannel, rawMinSupported, rawNotes, rawArtifacts);
        } catch (IllegalArgumentException e) {
            throw validation(e.getMessage());
        }
        if (draft.editionCode() != null) {
            editions.requireActive(draft.editionCode());
        }
        if (store.existsByScope(draft.editionCode(), draft.version(), draft.channel())) {
            throw duplicate();
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        UUID manifestId = UUID.randomUUID();
        SigningKeyRecord signingKey = signingKeys.current();
        Map<String, Object> payload = ReleaseManifests.payload(
                manifestId,
                draft.editionCode(),
                draft.version(),
                draft.channel(),
                draft.minSupportedVersion(),
                draft.notes(),
                draft.artifacts(),
                now,
                ReleaseManifests.MANIFEST_VERSION);
        ReleaseManifests.Signed signed = ReleaseManifests.sign(
                payload, signingKey.keyId(), Ed25519Keys.decodePrivateKey(signingKey.privateKey()));
        var operation = operations.record(
                OP_PUBLISH,
                "RELEASE",
                manifestId.toString(),
                principal.operatorId(),
                reason.trim(),
                "L2",
                key,
                REF_PREFIX + manifestId);
        ReleaseManifest manifest = new ReleaseManifest(
                manifestId,
                operation.id(),
                draft.editionCode(),
                draft.version(),
                draft.channel(),
                draft.minSupportedVersion(),
                draft.notes(),
                draft.artifacts(),
                ReleaseManifests.MANIFEST_VERSION,
                signingKey.keyId(),
                signed.document(),
                signed.documentHash(),
                "PUBLISHED",
                now,
                principal.operatorId(),
                null,
                null);
        try {
            store.insert(manifest, CanonicalJson.of(draft.artifacts()), CanonicalJson.of(signed.document()));
        } catch (DuplicateKeyException e) {
            throw duplicate();
        }
        store.insertEvent(manifestId, "PUBLISHED", principal.operatorId().toString(), now, "{}");
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("operationId", operation.id().toString());
        metadata.put("edition", draft.editionCode() == null ? "all" : draft.editionCode());
        metadata.put("version", draft.version());
        metadata.put("channel", draft.channel());
        metadata.put("artifacts", Integer.toString(draft.artifacts().size()));
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "RELEASE_PUBLISHED",
                "RELEASE",
                manifestId.toString(),
                metadata);
        return manifest;
    }

    @Transactional
    public ReleaseManifest revoke(
            OperatorPrincipal principal,
            UUID manifestId,
            String reason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<ReleaseManifest> replay = replay(key, OP_REVOKE);
        if (replay.isPresent()) {
            return replay.get();
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        ReleaseManifest manifest = require(manifestId);
        if (manifest.isRevoked()) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Release manifest is already revoked");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        if (store.revoke(manifestId, now, reason.trim()) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Release manifest is already revoked");
        }
        store.insertEvent(manifestId, "REVOKED", principal.operatorId().toString(), now, "{}");
        var operation = operations.record(
                OP_REVOKE,
                "RELEASE",
                manifestId.toString(),
                principal.operatorId(),
                reason.trim(),
                "L2",
                key,
                REF_PREFIX + manifestId);
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("operationId", operation.id().toString());
        metadata.put("edition", manifest.editionCode() == null ? "all" : manifest.editionCode());
        metadata.put("version", manifest.version());
        metadata.put("channel", manifest.channel());
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "RELEASE_REVOKED",
                "RELEASE",
                manifestId.toString(),
                metadata);
        return require(manifestId);
    }

    public List<ReleaseManifest> list(
            Instant before,
            int limit,
            String rawEdition,
            String rawVersion,
            String rawChannel,
            String rawStatus) {
        String edition = rawEdition == null || rawEdition.isBlank() ? null : EditionCodes.normalize(rawEdition);
        String version = rawVersion == null || rawVersion.isBlank() ? null : rawVersion.trim();
        if (version != null
                && (version.length() > ReleaseManifests.MAX_VERSION
                        || !ReleaseManifests.VERSION_PATTERN.matcher(version).matches())) {
            throw validation("Invalid version filter");
        }
        String channel;
        try {
            channel = ReleaseManifests.normalizeChannelOrNull(rawChannel);
        } catch (IllegalArgumentException e) {
            throw validation(e.getMessage());
        }
        String status = rawStatus == null || rawStatus.isBlank() ? null : rawStatus.trim().toUpperCase(Locale.ROOT);
        if (status != null && !STATUSES.contains(status)) {
            throw validation("Unknown release status");
        }
        return store.list(before, limit, edition, version, channel, status);
    }

    public ReleaseManifest require(UUID id) {
        return store.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Release manifest not found"));
    }

    public List<ReleaseEvent> eventsOf(UUID manifestId) {
        return store.listEvents(manifestId).stream().map(ReleaseService::toEvent).toList();
    }

    @Transactional
    public CurrentRelease currentForInstallation(Installation installation, String rawChannel) {
        String channel;
        try {
            channel = ReleaseManifests.normalizeChannelOrDefault(rawChannel);
        } catch (IllegalArgumentException e) {
            throw validation(e.getMessage());
        }
        ManagedInstance instance = instances.require(installation.instanceId());
        ReleaseManifest manifest = store.latestApplicable(instance.editionCode(), channel).orElse(null);
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("channel", channel);
        metadata.put("edition", instance.editionCode());
        metadata.put("state", manifest == null ? "NONE" : "PUBLISHED");
        if (manifest != null) {
            metadata.put("manifestId", manifest.id().toString());
            metadata.put("version", manifest.version());
        }
        audit.append(
                "AGENT",
                installation.id().toString(),
                "RELEASE_PULLED",
                "INSTALLATION",
                installation.id().toString(),
                metadata);
        ReleaseRef ref = manifest == null
                ? null
                : new ReleaseRef(
                        manifest.id(),
                        manifest.version(),
                        manifest.channel(),
                        manifest.editionCode() == null ? "all" : manifest.editionCode(),
                        manifest.publishedAt(),
                        manifest.documentHash(),
                        manifest.document());
        return new CurrentRelease(channel, instance.editionCode(), ref);
    }

    private String requireIdempotencyKey(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.IDEMPOTENCY_REQUIRED", "Idempotency-Key header is required");
        }
        String key = raw.trim();
        if (key.length() > 200) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Idempotency-Key is too long");
        }
        return key;
    }

    private Optional<ReleaseManifest> replay(String key, String expectedType) {
        var existing = operations.findByIdempotencyKey(key);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        if (!expectedType.equals(existing.get().operationType())) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotency key already used for another operation");
        }
        String reference = existing.get().resultReference();
        if (reference == null || !reference.startsWith(REF_PREFIX)) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotent operation result is unavailable");
        }
        return Optional.of(require(UUID.fromString(reference.substring(REF_PREFIX.length()))));
    }

    private static ApiException duplicate() {
        return new ApiException(
                HttpStatus.CONFLICT,
                "CC.CONFLICT",
                "A release manifest already exists for this edition, version and channel");
    }

    private static ApiException validation(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", detail);
    }

    private static ReleaseEvent toEvent(EventRecord e) {
        return new ReleaseEvent(e.id(), e.type(), e.actorId(), e.occurredAt(), e.metadata());
    }

    public record ReleaseEvent(
            long id, String type, String actorId, Instant occurredAt, Map<String, Object> metadata) {}

    public record ReleaseRef(
            UUID manifestId,
            String version,
            String channel,
            String edition,
            Instant releasedAt,
            String documentHash,
            Map<String, Object> document) {}

    public record CurrentRelease(String channel, String edition, ReleaseRef release) {}
}
