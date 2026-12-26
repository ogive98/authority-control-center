package com.authority.cc.licensing.infrastructure.http;

import com.authority.cc.identity.application.SessionContext;
import com.authority.cc.identity.application.SessionService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.licensing.application.SigningKeyAdminService;
import com.authority.cc.licensing.application.SigningKeyAdminService.SigningKeyRotationView;
import com.authority.cc.licensing.application.SigningKeyService;
import com.authority.cc.licensing.application.SigningKeyService.PublicKeyHistoryItem;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/operator/signing-keys")
public class OperatorSigningKeyController {

    private final SigningKeyAdminService signingKeys;
    private final SessionService sessions;

    public OperatorSigningKeyController(SigningKeyAdminService signingKeys, SessionService sessions) {
        this.signingKeys = signingKeys;
        this.sessions = sessions;
    }

    @GetMapping
    public List<PublicKeyHistoryItem> history(@AuthenticationPrincipal OperatorPrincipal principal) {
        return signingKeys.list(principal);
    }

    @GetMapping("/rotation-status")
    public SigningKeyService.RotationStatus rotationStatus(@AuthenticationPrincipal OperatorPrincipal principal) {
        return signingKeys.rotationStatus(principal);
    }

    @PostMapping("/rotate")
    public SigningKeyRotationView rotate(
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return signingKeys.rotate(principal, request.reason(), stepUpCode, idempotencyKey);
    }

    public record ReasonRequest(@NotBlank @Size(min = 8, max = 500) String reason) {}
}
