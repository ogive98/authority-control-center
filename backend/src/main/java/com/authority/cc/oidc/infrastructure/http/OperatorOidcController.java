package com.authority.cc.oidc.infrastructure.http;

import com.authority.cc.identity.application.SessionContext;
import com.authority.cc.identity.application.SessionService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.oidc.application.OidcClientService;
import com.authority.cc.oidc.application.OidcClientService.OidcClientCreatedView;
import com.authority.cc.oidc.application.OidcClientService.OidcClientView;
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
@RequestMapping("/control/v1/operator/oidc/clients")
public class OperatorOidcController {

    private final OidcClientService clients;
    private final SessionService sessions;

    public OperatorOidcController(OidcClientService clients, SessionService sessions) {
        this.clients = clients;
        this.sessions = sessions;
    }

    @GetMapping
    public List<OidcClientView> list(@AuthenticationPrincipal OperatorPrincipal principal) {
        return clients.list(principal);
    }

    @PostMapping
    public OidcClientCreatedView create(
            @Valid @RequestBody CreateClientRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return clients.create(
                principal,
                request.name(),
                request.clientType(),
                request.editionCode(),
                request.redirectUris(),
                request.postLogoutRedirectUris(),
                request.scopes(),
                request.reason(),
                stepUpCode,
                idempotencyKey);
    }

    @PostMapping("/{id}/disable")
    public OidcClientView disable(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return clients.disable(principal, id, request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/{id}/enable")
    public OidcClientView enable(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return clients.enable(principal, id, request.reason(), stepUpCode, idempotencyKey);
    }

    public record CreateClientRequest(
            @NotBlank @Size(min = 2, max = 120) String name,
            @NotBlank @Size(max = 30) String clientType,
            @Size(max = 30) String editionCode,
            @NotEmpty @Size(max = 10) List<@NotBlank @Size(max = 500) String> redirectUris,
            @Size(max = 10) List<@NotBlank @Size(max = 500) String> postLogoutRedirectUris,
            @Size(max = 4) List<@NotBlank @Size(max = 40) String> scopes,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record ReasonRequest(@NotBlank @Size(min = 8, max = 500) String reason) {}
}
