package com.authority.cc.support.infrastructure.http;

import com.authority.cc.identity.application.SessionContext;
import com.authority.cc.identity.application.SessionService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.support.application.RemoteSupportService;
import com.authority.cc.support.application.RemoteSupportService.RemoteCommandView;
import com.authority.cc.support.application.RemoteSupportService.RemoteView;
import com.authority.cc.support.application.RemoteSupportService.SessionDetail;
import com.authority.cc.support.application.RemoteSupportService.SessionList;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.Map;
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
@RequestMapping("/control/v1/operator/support")
public class OperatorRemoteSupportController {

    private final RemoteSupportService remote;
    private final SessionService sessions;

    public OperatorRemoteSupportController(RemoteSupportService remote, SessionService sessions) {
        this.remote = remote;
        this.sessions = sessions;
    }

    @PostMapping("/tickets/{id}/remote-sessions")
    public SessionDetail openSession(
            @PathVariable UUID id,
            @Valid @RequestBody OpenSessionRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return remote.openSession(principal, id, request.consentId(), request.reason(), stepUpCode, idempotencyKey);
    }

    @GetMapping("/tickets/{id}/remote-sessions")
    public SessionList listSessions(
            @PathVariable UUID id, @AuthenticationPrincipal OperatorPrincipal principal) {
        return remote.listSessions(principal, id);
    }

    @GetMapping("/remote-sessions/{id}")
    public SessionDetail session(@PathVariable UUID id, @AuthenticationPrincipal OperatorPrincipal principal) {
        return remote.session(principal, id);
    }

    @GetMapping("/remote-sessions/{id}/views/{kind}")
    public RemoteView view(
            @PathVariable UUID id, @PathVariable String kind, @AuthenticationPrincipal OperatorPrincipal principal) {
        return remote.view(principal, id, kind);
    }

    @PostMapping("/remote-sessions/{id}/commands")
    public RemoteCommandView requestCommand(
            @PathVariable UUID id,
            @Valid @RequestBody RemoteCommandRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return remote.requestCommand(
                principal, id, request.installationId(), request.commandType(), request.parameters(),
                request.expiresAt(), request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/remote-sessions/{id}/end")
    public SessionDetail endSession(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return remote.endSession(principal, id, request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/remote-sessions/{id}/revoke")
    public SessionDetail revokeSession(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return remote.revokeSession(principal, id, request.reason(), stepUpCode, idempotencyKey);
    }

    public record OpenSessionRequest(
            @NotNull UUID consentId, @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record ReasonRequest(@NotBlank @Size(min = 8, max = 500) String reason) {}

    public record RemoteCommandRequest(
            @NotNull UUID installationId,
            @NotBlank @Size(max = 40) String commandType,
            Map<String, Object> parameters,
            Instant expiresAt,
            @NotBlank @Size(min = 8, max = 500) String reason) {}
}
