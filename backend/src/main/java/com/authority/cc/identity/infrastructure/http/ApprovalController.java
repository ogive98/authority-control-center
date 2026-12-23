package com.authority.cc.identity.infrastructure.http;

import com.authority.cc.identity.application.ApprovalService;
import com.authority.cc.identity.application.ApprovalService.ApprovalPage;
import com.authority.cc.identity.application.ApprovalService.ApprovalView;
import com.authority.cc.identity.application.SessionContext;
import com.authority.cc.identity.application.SessionService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.shared.error.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.HttpStatus;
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
@RequestMapping("/control/v1/operator/approvals")
public class ApprovalController {

    private final ApprovalService approvals;
    private final SessionService sessions;

    public ApprovalController(ApprovalService approvals, SessionService sessions) {
        this.approvals = approvals;
        this.sessions = sessions;
    }

    @GetMapping
    public ApprovalPage list(
            @RequestParam(required = false) String state,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "25") int limit,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        return approvals.listApprovals(principal, state, parseCursor(cursor), limit);
    }

    @GetMapping("/{operationId}")
    public ApprovalView get(
            @PathVariable UUID operationId, @AuthenticationPrincipal OperatorPrincipal principal) {
        return approvals.getApproval(principal, operationId);
    }

    @PostMapping("/{operationId}/approve")
    public ApprovalView approve(
            @PathVariable UUID operationId,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return approvals.approve(principal, operationId, request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/{operationId}/reject")
    public ApprovalView reject(
            @PathVariable UUID operationId,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return approvals.reject(principal, operationId, request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/{operationId}/cancel")
    public ApprovalView cancel(
            @PathVariable UUID operationId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return approvals.cancel(principal, operationId, idempotencyKey);
    }

    private static UUID parseCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(cursor.trim());
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Invalid cursor");
        }
    }

    public record ReasonRequest(@NotBlank @Size(min = 8, max = 500) String reason) {}
}
