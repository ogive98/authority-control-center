package com.authority.cc.agent.infrastructure.http;

import com.authority.cc.agent.application.RuntimeClientPolicyService;
import com.authority.cc.agent.application.RuntimeClientPolicyService.RuntimeClientPolicy;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.domain.OperatorPrincipal;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/operator/runtime-client")
public class OperatorRuntimeClientController {

    private final RuntimeClientPolicyService policy;

    public OperatorRuntimeClientController(RuntimeClientPolicyService policy) {
        this.policy = policy;
    }

    @GetMapping("/policy")
    public RuntimeClientPolicy policy(@AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return policy.current();
    }
}
