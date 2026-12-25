package com.authority.cc.instances.infrastructure.http;

import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.web.Cursors;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.SessionContext;
import com.authority.cc.identity.application.SessionService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.instances.application.InstanceService;
import com.authority.cc.instances.application.InstanceService.IssuedToken;
import com.authority.cc.instances.domain.EnrollmentToken;
import com.authority.cc.instances.domain.Installation;
import com.authority.cc.instances.domain.ManagedInstance;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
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
@RequestMapping("/control/v1/operator")
public class InstanceController {

    private final InstanceService instances;
    private final SessionService sessions;

    public InstanceController(InstanceService instances, SessionService sessions) {
        this.instances = instances;
        this.sessions = sessions;
    }

    @PostMapping("/instances")
    public InstanceView create(
            @Valid @RequestBody CreateInstanceRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        ManagedInstance instance = instances.create(
                principal,
                request.customerId(),
                request.tenantId(),
                request.name(),
                request.editionCode(),
                request.environment() == null || request.environment().isBlank()
                        ? "production"
                        : request.environment(),
                request.reason(),
                stepUpCode);
        return InstanceView.from(instance, List.of(), List.of());
    }

    @GetMapping("/instances")
    public Page list(
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) String edition,
            @RequestParam(defaultValue = "25") int limit,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        int bounded = Math.max(1, Math.min(limit, 100));
        List<ManagedInstance> rows = instances.list(Cursors.parse(cursor), bounded + 1, edition);
        boolean hasMore = rows.size() > bounded;
        List<ManagedInstance> page = hasMore ? rows.subList(0, bounded) : rows;
        String next = hasMore ? Cursors.format(page.get(page.size() - 1).createdAt()) : null;
        return new Page(page.stream().map(this::view).toList(), next);
    }

    @GetMapping("/instances/{id}")
    public InstanceView get(@PathVariable UUID id, @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return view(instances.require(id));
    }

    @PostMapping("/instances/{id}/enrollment-tokens")
    public IssuedTokenView issueToken(
            @PathVariable UUID id,
            @Valid @RequestBody ActionReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        IssuedToken issued = instances.issueToken(principal, id, request.reason(), stepUpCode);
        return new IssuedTokenView(
                issued.token().id(),
                issued.rawToken(),
                issued.token().status(),
                issued.token().expiresAt(),
                issued.token().createdAt());
    }

    @PostMapping("/instances/{id}/enrollment-tokens/{tokenId}/revoke")
    public TokenView revokeToken(
            @PathVariable UUID id,
            @PathVariable UUID tokenId,
            @Valid @RequestBody ActionReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return TokenView.from(instances.revokeToken(principal, id, tokenId, request.reason(), stepUpCode));
    }

    @PostMapping("/instances/{id}/status")
    public InstanceView updateStatus(
            @PathVariable UUID id,
            @Valid @RequestBody StatusRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return view(instances.updateStatus(principal, id, request.status(), request.reason(), stepUpCode));
    }

    @PostMapping("/installations/{id}/revoke")
    public InstallationView revokeInstallation(
            @PathVariable UUID id,
            @Valid @RequestBody ActionReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return InstallationView.from(
                instances.revokeInstallation(principal, id, request.reason(), stepUpCode, idempotencyKey));
    }

    @PostMapping("/installations/{id}/rotate-key")
    public InstallationView rotateInstallationKey(
            @PathVariable UUID id,
            @Valid @RequestBody RotateInstallationKeyRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return InstallationView.from(instances.rotateInstallationKey(
                principal, id, request.publicKey(), request.reason(), stepUpCode, idempotencyKey));
    }

    private InstanceView view(ManagedInstance instance) {
        return InstanceView.from(
                instance, instances.tokensOf(instance.id()), instances.installationsOf(instance.id()));
    }

    public record CreateInstanceRequest(
            @NotNull UUID customerId,
            UUID tenantId,
            @NotBlank @Size(max = 120) String name,
            @NotBlank @Size(max = 30) String editionCode,
            @Size(max = 40) String environment,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record ActionReasonRequest(@NotBlank @Size(min = 8, max = 500) String reason) {}

    public record RotateInstallationKeyRequest(
            @NotBlank @Size(max = 512) String publicKey, @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record StatusRequest(
            @NotBlank @Size(max = 20) String status,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record Page(List<InstanceView> items, String nextCursor) {}

    public record TokenView(
            UUID id, String status, Instant expiresAt, Instant createdAt, Instant usedAt, Instant revokedAt) {
        static TokenView from(EnrollmentToken t) {
            return new TokenView(
                    t.id(), t.effectiveStatus(Instant.now()), t.expiresAt(), t.createdAt(), t.usedAt(), t.revokedAt());
        }
    }

    public record IssuedTokenView(UUID id, String token, String status, Instant expiresAt, Instant createdAt) {}

    public record InstallationView(
            UUID id,
            UUID instanceId,
            String machineFingerprint,
            String keyFingerprint,
            String appVersion,
            String platform,
            String hostname,
            String status,
            Instant enrolledAt,
            Instant lastSeenAt,
            String lastHealth,
            Long lastClockSkewMs,
            Instant revokedAt,
            String revokedReason) {
        static InstallationView from(Installation i) {
            return new InstallationView(
                    i.id(),
                    i.instanceId(),
                    i.machineFingerprint(),
                    Ed25519Keys.fingerprint(i.publicKey()),
                    i.appVersion(),
                    i.platform(),
                    i.hostname(),
                    i.status(),
                    i.enrolledAt(),
                    i.lastSeenAt(),
                    i.lastHealth(),
                    i.lastClockSkewMs(),
                    i.revokedAt(),
                    i.revokedReason());
        }
    }

    public record InstanceView(
            UUID id,
            UUID customerId,
            UUID tenantId,
            String name,
            String editionCode,
            String environment,
            String status,
            Instant createdAt,
            Instant updatedAt,
            List<InstallationView> installations,
            List<TokenView> enrollmentTokens) {
        static InstanceView from(ManagedInstance i, List<EnrollmentToken> tokens, List<Installation> installations) {
            return new InstanceView(
                    i.id(),
                    i.customerId(),
                    i.tenantId(),
                    i.name(),
                    i.editionCode(),
                    i.environment(),
                    i.status(),
                    i.createdAt(),
                    i.updatedAt(),
                    installations.stream().map(InstallationView::from).toList(),
                    tokens.stream().map(TokenView::from).toList());
        }
    }
}
