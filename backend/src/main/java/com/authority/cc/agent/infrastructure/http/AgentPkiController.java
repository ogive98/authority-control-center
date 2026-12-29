package com.authority.cc.agent.infrastructure.http;

import com.authority.cc.agent.application.AgentPkiService;
import com.authority.cc.agent.application.AgentPkiService.CaView;
import com.authority.cc.agent.application.AgentPkiService.IdentityView;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/agents")
public class AgentPkiController {

    private final AgentPkiService pki;

    public AgentPkiController(AgentPkiService pki) {
        this.pki = pki;
    }

    @GetMapping("/ca")
    public ResponseEntity<CaView> ca() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(pki.ca());
    }

    @GetMapping("/current/identity")
    public ResponseEntity<IdentityView> identity(HttpServletRequest http) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(pki.authenticate(http));
    }
}
