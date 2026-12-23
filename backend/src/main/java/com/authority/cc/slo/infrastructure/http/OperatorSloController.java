package com.authority.cc.slo.infrastructure.http;

import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.slo.application.SloService;
import com.authority.cc.slo.application.SloService.SloOverview;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/operator/slo")
public class OperatorSloController {

    private final SloService slo;

    public OperatorSloController(SloService slo) {
        this.slo = slo;
    }

    @GetMapping("/overview")
    public SloOverview overview(
            @RequestParam(required = false, defaultValue = "24h") String window,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return slo.overview(window);
    }
}
