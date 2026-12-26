package com.authority.cc.secrets.infrastructure.http;

import com.authority.cc.identity.application.SessionContext;
import com.authority.cc.identity.application.SessionService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.secrets.application.SecretVaultService;
import com.authority.cc.secrets.application.SecretVaultService.SecretRotationView;
import com.authority.cc.secrets.application.SecretVaultService.SecretVaultStatus;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/operator/secret-vault")
public class SecretVaultController {

    private final SecretVaultService vault;
    private final SessionService sessions;

    public SecretVaultController(SecretVaultService vault, SessionService sessions) {
        this.vault = vault;
        this.sessions = sessions;
    }

    @GetMapping("/status")
    public SecretVaultStatus status(@AuthenticationPrincipal OperatorPrincipal principal) {
        return vault.status(principal);
    }

    @PostMapping("/secrets/{name}/rotate")
    public SecretRotationView rotate(
            @PathVariable String name,
            @Valid @RequestBody RotateRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return vault.rotate(principal, name, request.reason(), stepUpCode, idempotencyKey);
    }

    public record RotateRequest(@NotBlank @Size(min = 8, max = 500) String reason) {}
}
