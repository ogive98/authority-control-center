package com.authority.cc.releases.infrastructure.http;

import com.authority.cc.agent.application.AgentService;
import com.authority.cc.instances.domain.Installation;
import com.authority.cc.releases.application.ReleaseService;
import com.authority.cc.releases.application.ReleaseService.CurrentRelease;
import com.authority.cc.releases.application.ReleaseService.ReleaseRef;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/installations/current")
public class AgentReleaseController {

    private final AgentService agent;
    private final ReleaseService releases;

    public AgentReleaseController(AgentService agent, ReleaseService releases) {
        this.agent = agent;
        this.releases = releases;
    }

    @GetMapping("/release")
    public CurrentReleaseResponse currentRelease(
            @RequestParam(required = false) String channel, HttpServletRequest http) {
        Installation installation = agent.authenticate(http, new byte[0]);
        CurrentRelease current = releases.currentForInstallation(installation, channel);
        return new CurrentReleaseResponse(current.channel(), current.edition(), current.release());
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record CurrentReleaseResponse(String channel, String edition, ReleaseRef release) {}
}
