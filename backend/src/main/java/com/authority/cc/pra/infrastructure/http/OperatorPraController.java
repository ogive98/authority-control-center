package com.authority.cc.pra.infrastructure.http;

import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.pra.application.PraService;
import com.authority.cc.pra.application.PraService.PraStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/operator/pra")
public class OperatorPraController {

    private final PraService pra;

    public OperatorPraController(PraService pra) {
        this.pra = pra;
    }

    @GetMapping("/status")
    public PraStatus status(@AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return pra.status();
    }
}
