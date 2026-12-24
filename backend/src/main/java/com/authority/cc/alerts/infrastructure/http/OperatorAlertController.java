package com.authority.cc.alerts.infrastructure.http;

import com.authority.cc.alerts.application.AlertService;
import com.authority.cc.alerts.application.AlertService.ChannelsView;
import com.authority.cc.alerts.application.AlertService.DeliveriesPage;
import com.authority.cc.alerts.application.AlertService.DeliveryView;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.SessionContext;
import com.authority.cc.identity.application.SessionService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/operator/alerts")
public class OperatorAlertController {

    private final AlertService alerts;
    private final SessionService sessions;

    public OperatorAlertController(AlertService alerts, SessionService sessions) {
        this.alerts = alerts;
        this.sessions = sessions;
    }

    @GetMapping("/channels")
    public ChannelsView channels(@AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return alerts.channels();
    }

    @GetMapping("/deliveries")
    public DeliveriesPage deliveries(
            @RequestParam(defaultValue = "50") int limit, @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return alerts.deliveries(limit);
    }

    @PostMapping("/test")
    public DeliveryView test(
            @Valid @RequestBody TestAlertRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return alerts.sendTest(principal, request.reason(), stepUpCode, idempotencyKey);
    }

    public record TestAlertRequest(@NotBlank @Size(min = 8, max = 500) String reason) {}
}
