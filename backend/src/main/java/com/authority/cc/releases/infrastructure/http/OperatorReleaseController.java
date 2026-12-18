package com.authority.cc.releases.infrastructure.http;

import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.SessionContext;
import com.authority.cc.identity.application.SessionService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.releases.application.ReleaseService;
import com.authority.cc.releases.application.ReleaseService.ReleaseEvent;
import com.authority.cc.releases.domain.ReleaseManifest;
import com.authority.cc.releases.domain.ReleaseManifests.Artifact;
import com.authority.cc.releases.domain.ReleaseManifests.ArtifactDraft;
import com.authority.cc.shared.web.Cursors;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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
@RequestMapping("/control/v1/operator/releases")
public class OperatorReleaseController {

    private final ReleaseService releases;
    private final SessionService sessions;

    public OperatorReleaseController(ReleaseService releases, SessionService sessions) {
        this.releases = releases;
        this.sessions = sessions;
    }

    @PostMapping
    public ReleaseView publish(
            @Valid @RequestBody PublishReleaseRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        List<ArtifactDraft> drafts = request.artifacts() == null
                ? List.of()
                : request.artifacts().stream()
                        .map(a -> a == null ? null : new ArtifactDraft(a.name(), a.sha256(), a.sizeBytes(), a.platform(), a.url()))
                        .toList();
        ReleaseManifest manifest = releases.publish(
                principal,
                request.editionCode(),
                request.version(),
                request.channel(),
                request.minSupportedVersion(),
                request.notes(),
                drafts,
                request.reason(),
                stepUpCode,
                idempotencyKey);
        return ReleaseView.from(manifest, null);
    }

    @GetMapping
    public Page list(
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) String edition,
            @RequestParam(required = false) String version,
            @RequestParam(required = false) String channel,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "25") int limit,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        int bounded = Math.max(1, Math.min(limit, 100));
        List<ReleaseManifest> rows =
                releases.list(Cursors.parse(cursor), bounded + 1, edition, version, channel, status);
        boolean hasMore = rows.size() > bounded;
        List<ReleaseManifest> page = hasMore ? rows.subList(0, bounded) : rows;
        String next = hasMore ? Cursors.format(page.get(page.size() - 1).publishedAt()) : null;
        return new Page(page.stream().map(m -> ReleaseView.from(m, null)).toList(), next);
    }

    @GetMapping("/{id}")
    public ReleaseView get(@PathVariable UUID id, @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        ReleaseManifest manifest = releases.require(id);
        List<ReleaseEventView> events =
                releases.eventsOf(id).stream().map(ReleaseEventView::from).toList();
        return ReleaseView.from(manifest, events);
    }

    @PostMapping("/{id}/revoke")
    public ReleaseView revoke(
            @PathVariable UUID id,
            @Valid @RequestBody RevokeReleaseRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        ReleaseManifest manifest = releases.revoke(principal, id, request.reason(), stepUpCode, idempotencyKey);
        return ReleaseView.from(manifest, null);
    }

    public record ArtifactRequest(
            @NotBlank @Size(max = 120) String name,
            @NotBlank @Size(max = 64) String sha256,
            Long sizeBytes,
            @Size(max = 10) String platform,
            @Size(max = 500) String url) {}

    public record PublishReleaseRequest(
            @Size(max = 30) String editionCode,
            @NotBlank @Size(max = 40) String version,
            @Size(max = 10) String channel,
            @Size(max = 40) String minSupportedVersion,
            @Size(max = 1000) String notes,
            @NotNull @Size(min = 1, max = 20) List<ArtifactRequest> artifacts,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record RevokeReleaseRequest(@NotBlank @Size(min = 8, max = 500) String reason) {}

    public record Page(List<ReleaseView> items, String nextCursor) {}

    public record ReleaseView(
            UUID id,
            UUID operationId,
            String editionCode,
            String version,
            String channel,
            String minSupportedVersion,
            String notes,
            List<Artifact> artifacts,
            int manifestVersion,
            String keyId,
            String documentHash,
            Map<String, Object> document,
            String status,
            Instant publishedAt,
            UUID publishedBy,
            Instant revokedAt,
            String revokedReason,
            List<ReleaseEventView> events) {
        static ReleaseView from(ReleaseManifest m, List<ReleaseEventView> events) {
            return new ReleaseView(
                    m.id(),
                    m.operationId(),
                    m.editionCode(),
                    m.version(),
                    m.channel(),
                    m.minSupportedVersion(),
                    m.notes(),
                    m.artifacts(),
                    m.manifestVersion(),
                    m.keyId(),
                    m.documentHash(),
                    m.document(),
                    m.status(),
                    m.publishedAt(),
                    m.publishedBy(),
                    m.revokedAt(),
                    m.revokedReason(),
                    events);
        }
    }

    public record ReleaseEventView(
            long id, String type, String actorId, Instant occurredAt, Map<String, Object> metadata) {
        static ReleaseEventView from(ReleaseEvent e) {
            return new ReleaseEventView(e.id(), e.type(), e.actorId(), e.occurredAt(), e.metadata());
        }
    }
}
