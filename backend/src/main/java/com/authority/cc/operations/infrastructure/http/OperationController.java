package com.authority.cc.operations.infrastructure.http;

import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.operations.domain.Operation;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/operator/operations")
public class OperationController {

    private final OperationService operations;

    public OperationController(OperationService operations) {
        this.operations = operations;
    }

    @GetMapping("/{id}")
    public Operation get(@PathVariable UUID id, @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireAuditRead(principal);
        return operations.requireById(id);
    }
}
