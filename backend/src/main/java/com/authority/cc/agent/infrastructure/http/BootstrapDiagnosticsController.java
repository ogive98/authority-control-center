package com.authority.cc.agent.infrastructure.http;

import com.authority.cc.agent.application.BootstrapDiagnosticsService;
import com.authority.cc.agent.application.BootstrapDiagnosticsService.DiagnosticsView;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.domain.OperatorPrincipal;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/operator/installations")
public class BootstrapDiagnosticsController {

    private final BootstrapDiagnosticsService diagnostics;

    public BootstrapDiagnosticsController(BootstrapDiagnosticsService diagnostics) {
        this.diagnostics = diagnostics;
    }

    @GetMapping("/{id}/bootstrap-diagnostics")
    public DiagnosticsView get(@PathVariable UUID id, @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return diagnostics.diagnostics(id);
    }
}
