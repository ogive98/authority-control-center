package com.authority.cc.identity.infrastructure.http;

import com.authority.cc.identity.application.OperatorAdminService;
import com.authority.cc.identity.application.OperatorAdminService.OperatorAdminView;
import com.authority.cc.identity.application.OperatorAdminService.OperatorCreatedView;
import com.authority.cc.identity.application.OperatorAdminService.OperatorSessionView;
import com.authority.cc.identity.application.OperatorAdminService.SessionRevokedView;
import com.authority.cc.identity.application.OperatorAdminService.SessionsRevokedView;
import com.authority.cc.identity.application.OperatorAdminService.TotpResetView;
import com.authority.cc.identity.application.SessionContext;
import com.authority.cc.identity.application.SessionService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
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
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/operator/operators")
public class OperatorAdminController {

    private final OperatorAdminService operators;
    private final SessionService sessions;

    public OperatorAdminController(OperatorAdminService operators, SessionService sessions) {
        this.operators = operators;
        this.sessions = sessions;
    }

    @GetMapping
    public List<OperatorAdminView> list(@AuthenticationPrincipal OperatorPrincipal principal) {
        return operators.list(principal);
    }

    @PostMapping
    public OperatorCreatedView create(
            @Valid @RequestBody CreateOperatorRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return operators.create(
                principal,
                request.email(),
                request.displayName(),
                request.roles(),
                request.temporaryPassword(),
                request.reason(),
                stepUpCode,
                idempotencyKey);
    }

    @PostMapping("/{id}/disable")
    public OperatorAdminView disable(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return operators.disable(principal, id, request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/{id}/enable")
    public OperatorAdminView enable(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return operators.enable(principal, id, request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/{id}/reset-password")
    public OperatorAdminView resetPassword(
            @PathVariable UUID id,
            @Valid @RequestBody ResetPasswordRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return operators.resetPassword(
                principal, id, request.newPassword(), request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/{id}/reset-totp")
    public TotpResetView resetTotp(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return operators.resetTotp(principal, id, request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/{id}/revoke-sessions")
    public SessionsRevokedView revokeSessions(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return operators.revokeSessions(principal, id, request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/{id}/roles")
    public OperatorAdminView changeRoles(
            @PathVariable UUID id,
            @Valid @RequestBody ChangeRolesRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return operators.changeRoles(
                principal, id, request.roles(), request.reason(), stepUpCode, idempotencyKey);
    }

    @GetMapping("/{id}/sessions")
    public List<OperatorSessionView> listSessions(
            @PathVariable UUID id, @AuthenticationPrincipal OperatorPrincipal principal) {
        return operators.listSessions(principal, id);
    }

    @PostMapping("/{id}/sessions/{sessionId}/revoke")
    public SessionRevokedView revokeSession(
            @PathVariable UUID id,
            @PathVariable UUID sessionId,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return operators.revokeSession(
                principal, id, sessionId, request.reason(), stepUpCode, idempotencyKey);
    }

    public record CreateOperatorRequest(
            @NotBlank @Size(max = 254) String email,
            @NotBlank @Size(max = 120) String displayName,
            @NotEmpty List<String> roles,
            @NotBlank @Size(max = 200) String temporaryPassword,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record ResetPasswordRequest(
            @NotBlank @Size(max = 200) String newPassword, @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record ChangeRolesRequest(
            @NotEmpty List<String> roles, @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record ReasonRequest(@NotBlank @Size(min = 8, max = 500) String reason) {}
}
