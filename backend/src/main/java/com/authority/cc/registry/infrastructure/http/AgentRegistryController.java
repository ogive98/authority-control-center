package com.authority.cc.registry.infrastructure.http;

import com.authority.cc.agent.application.AgentService;
import com.authority.cc.instances.domain.Installation;
import com.authority.cc.registry.application.RegistryService;
import com.authority.cc.registry.application.RegistryService.DeclarationResult;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/installations")
public class AgentRegistryController {

    private final AgentService agent;
    private final RegistryService registry;

    public AgentRegistryController(AgentService agent, RegistryService registry) {
        this.agent = agent;
        this.registry = registry;
    }

    @PostMapping("/registry")
    public DeclarationResult declare(
            @RequestBody(required = false) byte[] rawBody, HttpServletRequest http) {
        Installation installation = agent.authenticate(http, rawBody);
        return registry.record(installation, rawBody);
    }
}
