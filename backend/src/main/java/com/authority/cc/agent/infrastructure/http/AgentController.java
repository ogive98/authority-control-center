package com.authority.cc.agent.infrastructure.http;

import com.authority.cc.agent.application.AgentPkiService;
import com.authority.cc.agent.application.AgentPkiService.IssuedView;
import com.authority.cc.agent.application.AgentService;
import com.authority.cc.agent.application.AgentService.EnrollResult;
import com.authority.cc.agent.application.AgentService.HeartbeatResult;
import com.authority.cc.agent.application.RuntimeBootstrapService;
import com.authority.cc.agent.application.RuntimeBootstrapService.RuntimeBootstrap;
import com.authority.cc.agent.application.TelemetryService;
import com.authority.cc.agent.application.TelemetryService.TelemetryResult;
import com.authority.cc.entitlements.application.EntitlementService.CurrentEntitlement;
import com.authority.cc.instances.domain.Installation;
import com.authority.cc.instances.domain.ManagedInstance;
import com.authority.cc.licensing.application.LicenseService.CurrentLicense;
import com.authority.cc.customers.domain.PlatformCustomer;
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
    private final RuntimeBootstrapService runtimeBootstrap;
    private final AgentPkiService pki;

    public AgentController(
            AgentService agent,
            TelemetryService telemetry,
            RuntimeBootstrapService runtimeBootstrap,
            AgentPkiService pki) {
        this.agent = agent;
        this.telemetry = telemetry;
        this.runtimeBootstrap = runtimeBootstrap;
        this.pki = pki;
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

    @PostMapping("/current/agent-certificate")
    public ResponseEntity<IssuedView> issueAgentCertificate(
            @RequestBody(required = false) byte[] rawBody, HttpServletRequest http) {
        Installation installation = agent.authenticate(http, rawBody);
        return ResponseEntity.status(HttpStatus.CREATED)
                .header("Cache-Control", "no-store")
                .body(pki.issue(installation, rawBody));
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

    @GetMapping("/current/bootstrap")
    public ResponseEntity<RuntimeBootstrapResponse> currentBootstrap(HttpServletRequest http) {
        Installation installation = agent.authenticate(http, new byte[0]);
        RuntimeBootstrap boot = runtimeBootstrap.current(installation);
        Installation i = boot.installation();
        ManagedInstance instance = boot.instance();
        PlatformCustomer customer = boot.customer();
        CurrentLicense license = boot.license();
        CurrentEntitlement entitlement = boot.entitlement();
        RuntimeBootstrapResponse response = new RuntimeBootstrapResponse(
                boot.serverTime(),
                new BootstrapInstallation(
                        i.id(),
                        i.instanceId(),
                        i.status(),
                        i.appVersion(),
                        i.platform(),
                        i.hostname(),
                        i.enrolledAt(),
                        i.lastSeenAt(),
                        i.lastHealth()),
                new BootstrapInstance(
                        instance.id(),
                        instance.customerId(),
                        instance.tenantId(),
                        instance.name(),
                        instance.editionCode(),
                        instance.environment(),
                        instance.status()),
                new BootstrapCustomer(customer.id(), customer.name()),
                new BootstrapLicense(license.state().name(), license.document()),
                new BootstrapEntitlement(
                        entitlement.state().name(), entitlement.assignmentId(), entitlement.document()),
                new BootstrapSigning(
                        boot.signing().algorithm(), boot.signing().keyId(), boot.signing().publicKey()),
                boot.bundle());
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(response);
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

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record RuntimeBootstrapResponse(
            java.time.Instant serverTime,
            BootstrapInstallation installation,
            BootstrapInstance instance,
            BootstrapCustomer customer,
            BootstrapLicense license,
            BootstrapEntitlement entitlement,
            BootstrapSigning signing,
            Map<String, Object> bundle) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record BootstrapInstallation(
            java.util.UUID id,
            java.util.UUID instanceId,
            String status,
            String appVersion,
            String platform,
            String hostname,
            java.time.Instant enrolledAt,
            java.time.Instant lastSeenAt,
            String lastHealth) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record BootstrapInstance(
            java.util.UUID id,
            java.util.UUID customerId,
            java.util.UUID tenantId,
            String name,
            String edition,
            String environment,
            String status) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record BootstrapCustomer(java.util.UUID id, String name) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record BootstrapLicense(String state, Map<String, Object> document) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record BootstrapEntitlement(
            String state, java.util.UUID assignmentId, Map<String, Object> document) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record BootstrapSigning(String algorithm, String keyId, String publicKey) {}
}
