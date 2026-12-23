package com.authority.cc.portal.infrastructure.http;

import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.SessionContext;
import com.authority.cc.identity.application.SessionService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.portal.application.PortalCheckoutService;
import com.authority.cc.portal.domain.PortalCheckout;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Supervision opérateur des commandes du portail public et confirmation manuelle hors ligne. */
@RestController
@RequestMapping("/control/v1/operator/portal")
public class OperatorPortalController {

    private final PortalCheckoutService checkouts;
    private final SessionService sessions;

    public OperatorPortalController(PortalCheckoutService checkouts, SessionService sessions) {
        this.checkouts = checkouts;
        this.sessions = sessions;
    }

    @GetMapping("/checkouts")
    public List<PortalCheckout> listCheckouts(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "50") int limit,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return checkouts.listAll(status, limit);
    }

    @GetMapping("/checkouts/{id}")
    public PortalCheckout getCheckout(
            @PathVariable UUID id, @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return checkouts.require(id);
    }

    @PostMapping("/checkouts/{id}/confirm")
    public PortalCheckout confirmCheckout(
            @PathVariable UUID id,
            @Valid @RequestBody ConfirmRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return checkouts.confirmManual(principal, id, request.reference(), request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/checkouts/{id}/cancel")
    public PortalCheckout cancelCheckout(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return checkouts.cancelByOperator(principal, id, request.reason(), stepUpCode, idempotencyKey);
    }

    public record ConfirmRequest(@Size(max = 120) String reference, @Size(max = 500) String reason) {}

    public record ReasonRequest(@Size(max = 500) String reason) {}
}
