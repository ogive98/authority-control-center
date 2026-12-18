package com.authority.cc.agent.infrastructure.http;

import com.authority.cc.agent.application.TelemetryService;
import com.authority.cc.agent.application.TelemetryService.InstanceTelemetryView;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.domain.OperatorPrincipal;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/operator/instances")
public class OperatorTelemetryController {

    private final TelemetryService telemetry;

    public OperatorTelemetryController(TelemetryService telemetry) {
        this.telemetry = telemetry;
    }

    @GetMapping("/{instanceId}/telemetry")
    public InstanceTelemetryView telemetry(
            @PathVariable UUID instanceId, @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return telemetry.telemetryOfInstance(instanceId);
    }
}
