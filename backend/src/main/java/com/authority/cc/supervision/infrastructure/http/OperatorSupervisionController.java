package com.authority.cc.supervision.infrastructure.http;

import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.supervision.application.SupervisionService;
import com.authority.cc.supervision.application.SupervisionService.ConnectionsPage;
import com.authority.cc.supervision.application.SupervisionService.OperationsPage;
import com.authority.cc.supervision.application.SupervisionService.SupervisionOverview;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/operator/supervision")
public class OperatorSupervisionController {

    private final SupervisionService supervision;

    public OperatorSupervisionController(SupervisionService supervision) {
        this.supervision = supervision;
    }

    @GetMapping("/overview")
    public SupervisionOverview overview(
            @RequestParam(required = false) String edition, @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return supervision.overview(edition);
    }

    @GetMapping("/connections")
    public ConnectionsPage connections(
            @RequestParam(required = false) String edition,
            @RequestParam(required = false) String state,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return supervision.connections(edition, state, cursor, limit);
    }

    @GetMapping("/operations")
    public OperationsPage operations(
            @RequestParam(required = false) String edition,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String riskLevel,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return supervision.operations(edition, type, riskLevel, cursor, limit);
    }
}
