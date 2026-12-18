package com.authority.cc.licensing.infrastructure.http;

import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.SessionContext;
import com.authority.cc.identity.application.SessionService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.licensing.application.LicenseService;
import com.authority.cc.licensing.application.LicenseService.LicenseEvent;
import com.authority.cc.licensing.domain.License;
import com.authority.cc.shared.web.Cursors;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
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
@RequestMapping("/control/v1/operator/licenses")
public class LicenseController {

    private final LicenseService licenses;
    private final SessionService sessions;

    public LicenseController(LicenseService licenses, SessionService sessions) {
        this.licenses = licenses;
        this.sessions = sessions;
    }

    @PostMapping
    public LicenseView issue(
            @Valid @RequestBody IssueLicenseRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        License license = licenses.issue(
                principal,
                request.instanceId(),
                request.plan(),
                request.expiresAt(),
                request.graceDays() == null ? 0 : request.graceDays(),
                request.reason(),
                stepUpCode,
                idempotencyKey);
        return LicenseView.from(license, licenses.stateOf(license));
    }

    @GetMapping
    public Page list(
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) String edition,
            @RequestParam(defaultValue = "25") int limit,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        int bounded = Math.max(1, Math.min(limit, 100));
        List<License> rows = licenses.list(Cursors.parse(cursor), bounded + 1, edition);
        boolean hasMore = rows.size() > bounded;
        List<License> page = hasMore ? rows.subList(0, bounded) : rows;
        String next = hasMore ? Cursors.format(page.get(page.size() - 1).issuedAt()) : null;
        return new Page(page.stream().map(l -> LicenseView.from(l, licenses.stateOf(l))).toList(), next);
    }

    @GetMapping("/{id}")
    public LicenseView get(@PathVariable UUID id, @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        License license = licenses.require(id);
        List<LicenseEventView> events =
                licenses.eventsOf(id).stream().map(LicenseEventView::from).toList();
        return LicenseView.from(license, licenses.stateOf(license), events);
    }

    @PostMapping("/{id}/revoke")
    public LicenseView revoke(
            @PathVariable UUID id,
            @Valid @RequestBody RevokeLicenseRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        License license = licenses.revoke(principal, id, request.reason(), stepUpCode, idempotencyKey);
        return LicenseView.from(license, licenses.stateOf(license));
    }

    public record IssueLicenseRequest(
            @NotNull UUID instanceId,
            @NotBlank @Size(max = 60) String plan,
            @NotNull Instant expiresAt,
            @Min(0) @Max(365) Integer graceDays,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record RevokeLicenseRequest(@NotBlank @Size(min = 8, max = 500) String reason) {}

    public record Page(List<LicenseView> items, String nextCursor) {}

    public record LicenseView(
            UUID id,
            UUID customerId,
            UUID instanceId,
            String editionCode,
            String plan,
            String status,
            Instant issuedAt,
            Instant expiresAt,
            int graceDays,
            int licenseVersion,
            String keyId,
            String documentHash,
            Map<String, Object> document,
            Instant revokedAt,
            String revokedReason,
            String state,
            List<LicenseEventView> events) {
        static LicenseView from(License l, com.authority.cc.licensing.domain.LicenseState state) {
            return from(l, state, null);
        }

        static LicenseView from(
                License l, com.authority.cc.licensing.domain.LicenseState state, List<LicenseEventView> events) {
            return new LicenseView(
                    l.id(),
                    l.customerId(),
                    l.instanceId(),
                    l.editionCode(),
                    l.plan(),
                    l.status(),
                    l.issuedAt(),
                    l.expiresAt(),
                    l.graceDays(),
                    l.licenseVersion(),
                    l.keyId(),
                    l.documentHash(),
                    l.document(),
                    l.revokedAt(),
                    l.revokedReason(),
                    state.name(),
                    events);
        }
    }

    public record LicenseEventView(
            long id, String type, String actorId, Instant occurredAt, Map<String, Object> metadata) {
        static LicenseEventView from(LicenseEvent e) {
            return new LicenseEventView(e.id(), e.type(), e.actorId(), e.occurredAt(), e.metadata());
        }
    }
}
