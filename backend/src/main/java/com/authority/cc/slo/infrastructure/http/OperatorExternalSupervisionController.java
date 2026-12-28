package com.authority.cc.slo.infrastructure.http;

import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.slo.application.ExternalSupervisionService;
import com.authority.cc.slo.application.ExternalSupervisionService.ExternalSupervisionStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/operator/external-supervision")
public class OperatorExternalSupervisionController {

    private final ExternalSupervisionService external;

    public OperatorExternalSupervisionController(ExternalSupervisionService external) {
        this.external = external;
    }

    @GetMapping("/status")
    public ExternalSupervisionStatus status(@AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return external.status();
    }
}
