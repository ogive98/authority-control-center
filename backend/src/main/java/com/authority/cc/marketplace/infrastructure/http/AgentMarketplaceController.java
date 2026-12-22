package com.authority.cc.marketplace.infrastructure.http;

import com.authority.cc.agent.application.AgentService;
import com.authority.cc.instances.domain.Installation;
import com.authority.cc.marketplace.application.MarketplaceService;
import com.authority.cc.marketplace.application.MarketplaceService.AgentCatalog;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/installations/current")
public class AgentMarketplaceController {

    private final AgentService agent;
    private final MarketplaceService marketplace;

    public AgentMarketplaceController(AgentService agent, MarketplaceService marketplace) {
        this.agent = agent;
        this.marketplace = marketplace;
    }

    @GetMapping("/marketplace")
    public AgentCatalog marketplace(
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String appVersion,
            HttpServletRequest http) {
        Installation installation = agent.authenticate(http, new byte[0]);
        return marketplace.agentCatalog(installation, category, appVersion);
    }
}
