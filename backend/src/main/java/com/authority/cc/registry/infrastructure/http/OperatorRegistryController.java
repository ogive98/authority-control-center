package com.authority.cc.registry.infrastructure.http;

import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.SessionContext;
import com.authority.cc.identity.application.SessionService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.registry.application.RegistryService;
import com.authority.cc.registry.application.RegistryService.ComponentGovernanceView;
import com.authority.cc.registry.application.RegistryService.ComponentsView;
import com.authority.cc.registry.application.RegistryService.InstanceRegistryView;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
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

@RestController
@RequestMapping("/control/v1/operator")
public class OperatorRegistryController {

    private final RegistryService registry;
    private final SessionService sessions;

    public OperatorRegistryController(RegistryService registry, SessionService sessions) {
        this.registry = registry;
        this.sessions = sessions;
    }

    @GetMapping("/registry/components")
    public ComponentsView components(
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) String edition,
            @RequestParam(required = false) UUID instanceId,
            @RequestParam(defaultValue = "50") int limit,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return registry.components(edition, instanceId, cursor, limit);
    }

    @GetMapping("/instances/{instanceId}/registry")
    public InstanceRegistryView instanceRegistry(
            @PathVariable UUID instanceId, @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return registry.instanceRegistry(instanceId);
    }

    @PostMapping("/registry/components/{key}/lifecycle")
    public ComponentGovernanceView setLifecycle(
            @PathVariable String key,
            @Valid @RequestBody LifecycleRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return registry.setLifecycle(
                principal, key, request.lifecycle(), request.note(), request.reason(), stepUpCode);
    }

    public record LifecycleRequest(
            @NotBlank @Size(max = 20) String lifecycle,
            @Size(max = 500) String note,
            @NotBlank @Size(min = 8, max = 500) String reason) {}
}
