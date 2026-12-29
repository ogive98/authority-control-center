package com.authority.cc.agent.infrastructure.http;

import com.authority.cc.agent.application.AgentPkiService;
import com.authority.cc.agent.domain.AgentCertificate;
import com.authority.cc.identity.application.SessionContext;
import com.authority.cc.identity.application.SessionService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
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
@RequestMapping("/control/v1/operator/installations/{installationId}/agent-certificates")
public class OperatorAgentCertificateController {

    private final AgentPkiService pki;
    private final SessionService sessions;

    public OperatorAgentCertificateController(AgentPkiService pki, SessionService sessions) {
        this.pki = pki;
        this.sessions = sessions;
    }

    @GetMapping
    public List<AgentCertificate> list(
            @PathVariable UUID installationId,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        return pki.list(principal, installationId);
    }

    @PostMapping("/{certificateId}/revoke")
    public AgentCertificate revoke(
            @PathVariable UUID installationId,
            @PathVariable UUID certificateId,
            @Valid @RequestBody RevokeRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return pki.revoke(
                principal, installationId, certificateId, request.reason(), stepUpCode, idempotencyKey);
    }

    public record RevokeRequest(@NotBlank @Size(min = 8, max = 500) String reason) {}
}
