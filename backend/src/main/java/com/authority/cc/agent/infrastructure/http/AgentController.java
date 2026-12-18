package com.authority.cc.agent.infrastructure.http;

import com.authority.cc.agent.application.AgentService;
import com.authority.cc.agent.application.AgentService.EnrollResult;
import com.authority.cc.agent.application.AgentService.HeartbeatResult;
import com.authority.cc.agent.application.TelemetryService;
import com.authority.cc.agent.application.TelemetryService.TelemetryResult;
import com.authority.cc.entitlements.application.EntitlementService.CurrentEntitlement;
import com.authority.cc.instances.domain.Installation;
import com.authority.cc.licensing.application.LicenseService.CurrentLicense;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/installations")
public class AgentController {

    private final AgentService agent;
    private final TelemetryService telemetry;

    public AgentController(AgentService agent, TelemetryService telemetry) {
        this.agent = agent;
        this.telemetry = telemetry;
    }

    @PostMapping("/enroll")
    public ResponseEntity<EnrollResult> enroll(@Valid @RequestBody EnrollRequest request) {
        EnrollResult result = agent.enroll(
                request.token(),
                request.machineFingerprint(),
                request.publicKey(),
                request.appVersion(),
                request.platform(),
                request.hostname());
        return ResponseEntity.status(HttpStatus.CREATED).body(result);
    }

    @PostMapping("/heartbeat")
    public HeartbeatResult heartbeat(
            @RequestBody(required = false) byte[] rawBody, HttpServletRequest http) {
        Installation installation = agent.authenticate(http, rawBody);
        return agent.heartbeat(installation, rawBody);
    }

    @PostMapping("/telemetry")
    public TelemetryResult ingestTelemetry(
            @RequestBody(required = false) byte[] rawBody, HttpServletRequest http) {
        Installation installation = agent.authenticate(http, rawBody);
        return telemetry.record(installation, rawBody);
    }

    @GetMapping("/current/license")
    public CurrentLicenseResponse currentLicense(HttpServletRequest http) {
        Installation installation = agent.authenticate(http, new byte[0]);
        CurrentLicense current = agent.currentLicense(installation);
        return new CurrentLicenseResponse(current.state().name(), current.document());
    }

    @GetMapping("/current/entitlements")
    public CurrentEntitlementResponse currentEntitlements(HttpServletRequest http) {
        Installation installation = agent.authenticate(http, new byte[0]);
        CurrentEntitlement current = agent.currentEntitlements(installation);
        return new CurrentEntitlementResponse(current.document());
    }

    public record EnrollRequest(
            @NotBlank @Pattern(regexp = "^CCENR-[A-Z0-9-]+$") @Size(max = 40) String token,
            @NotBlank @Size(max = 255) String machineFingerprint,
            @NotBlank @Size(max = 512) String publicKey,
            @NotBlank @Size(max = 64) String appVersion,
            @NotBlank @Size(max = 64) String platform,
            @Size(max = 255) String hostname) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record CurrentLicenseResponse(String state, Map<String, Object> document) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record CurrentEntitlementResponse(Map<String, Object> assignment) {}
}
