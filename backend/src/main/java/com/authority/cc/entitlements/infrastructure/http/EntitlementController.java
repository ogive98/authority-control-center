package com.authority.cc.entitlements.infrastructure.http;

import com.authority.cc.entitlements.application.EntitlementService;
import com.authority.cc.entitlements.application.EntitlementService.EntitlementEvent;
import com.authority.cc.entitlements.domain.EntitlementAssignment;
import com.authority.cc.entitlements.domain.EntitlementState;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.SessionContext;
import com.authority.cc.identity.application.SessionService;
import com.authority.cc.identity.domain.OperatorPrincipal;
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
@RequestMapping("/control/v1/operator/entitlements")
public class EntitlementController {

    private final EntitlementService entitlements;
    private final SessionService sessions;

    public EntitlementController(EntitlementService entitlements, SessionService sessions) {
        this.entitlements = entitlements;
        this.sessions = sessions;
    }

    @PostMapping
    public EntitlementView assign(
            @Valid @RequestBody AssignEntitlementRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        EntitlementAssignment assignment = entitlements.assign(
                principal,
                request.instanceId(),
                request.modules(),
                request.limits(),
                request.effectiveFrom(),
                request.expiresAt(),
                request.reason(),
                stepUpCode,
                idempotencyKey);
        return EntitlementView.from(assignment, entitlements.stateOf(assignment), null);
    }

    @GetMapping
    public Page list(
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) String edition,
            @RequestParam(required = false) UUID instanceId,
            @RequestParam(defaultValue = "25") int limit,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        int bounded = Math.max(1, Math.min(limit, 100));
        List<EntitlementAssignment> rows = entitlements.list(Cursors.parse(cursor), bounded + 1, edition, instanceId);
        boolean hasMore = rows.size() > bounded;
        List<EntitlementAssignment> page = hasMore ? rows.subList(0, bounded) : rows;
        String next = hasMore ? Cursors.format(page.get(page.size() - 1).assignedAt()) : null;
        return new Page(
                page.stream()
                        .map(a -> EntitlementView.from(a, entitlements.stateOf(a), null))
                        .toList(),
                next);
    }

    @GetMapping("/{id}")
    public EntitlementView get(@PathVariable UUID id, @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        EntitlementAssignment assignment = entitlements.require(id);
        List<EntitlementEventView> events =
                entitlements.eventsOf(id).stream().map(EntitlementEventView::from).toList();
        return EntitlementView.from(assignment, entitlements.stateOf(assignment), events);
    }

    @PostMapping("/{id}/revoke")
    public EntitlementView revoke(
            @PathVariable UUID id,
            @Valid @RequestBody RevokeEntitlementRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        EntitlementAssignment assignment =
                entitlements.revoke(principal, id, request.reason(), stepUpCode, idempotencyKey);
        return EntitlementView.from(assignment, entitlements.stateOf(assignment), null);
    }

    public record AssignEntitlementRequest(
            @NotNull UUID instanceId,
            List<String> modules,
            Map<String, Long> limits,
            Instant effectiveFrom,
            @NotNull Instant expiresAt,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record RevokeEntitlementRequest(@NotBlank @Size(min = 8, max = 500) String reason) {}

    public record Page(List<EntitlementView> items, String nextCursor) {}

    public record EntitlementView(
            UUID id,
            UUID customerId,
            UUID instanceId,
            String editionCode,
            String status,
            Instant effectiveFrom,
            Instant expiresAt,
            int assignmentVersion,
            String keyId,
            String documentHash,
            Map<String, Object> document,
            List<String> modules,
            Map<String, Long> limits,
            UUID assignedBy,
            Instant assignedAt,
            Instant revokedAt,
            String revokedReason,
            String state,
            List<EntitlementEventView> events) {
        static EntitlementView from(
                EntitlementAssignment a, EntitlementState state, List<EntitlementEventView> events) {
            return new EntitlementView(
                    a.id(),
                    a.customerId(),
                    a.instanceId(),
                    a.editionCode(),
                    a.status(),
                    a.effectiveFrom(),
                    a.expiresAt(),
                    a.assignmentVersion(),
                    a.keyId(),
                    a.documentHash(),
                    a.document(),
                    a.modules(),
                    a.limits(),
                    a.assignedBy(),
                    a.assignedAt(),
                    a.revokedAt(),
                    a.revokedReason(),
                    state.name(),
                    events);
        }
    }

    public record EntitlementEventView(
            long id, String type, String actorId, Instant occurredAt, Map<String, Object> metadata) {
        static EntitlementEventView from(EntitlementEvent e) {
            return new EntitlementEventView(e.id(), e.type(), e.actorId(), e.occurredAt(), e.metadata());
        }
    }
}
