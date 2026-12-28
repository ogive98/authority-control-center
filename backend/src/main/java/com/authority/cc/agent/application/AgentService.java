package com.authority.cc.agent.application;

import com.authority.cc.agent.domain.AgentSignature;
import com.authority.cc.customers.application.CustomerService;
import com.authority.cc.customers.domain.PlatformCustomer;
import com.authority.cc.entitlements.application.EntitlementService;
import com.authority.cc.entitlements.application.EntitlementService.CurrentEntitlement;
import com.authority.cc.instances.application.InstanceService;
import com.authority.cc.instances.domain.EnrollmentToken;
import com.authority.cc.instances.domain.EnrollmentTokens;
import com.authority.cc.instances.domain.Installation;
import com.authority.cc.instances.domain.ManagedInstance;
import com.authority.cc.instances.infrastructure.persistence.InstanceStore;
import com.authority.cc.licensing.application.LicenseService;
import com.authority.cc.licensing.application.LicenseService.CurrentLicense;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.error.ApiException;
import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.security.PublicKey;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AgentService {

    private static final List<String> HEALTH_VALUES = List.of("OK", "DEGRADED", "FAILING");

    private final InstanceStore store;
    private final InstanceService instances;
    private final CustomerService customers;
    private final LicenseService licenses;
    private final EntitlementService entitlements;
    private final AuditService audit;
    private final ObjectMapper json;
    private final RuntimeClientPolicyService clientPolicy;
    private final Duration clockSkew;

    public AgentService(
            InstanceStore store,
            InstanceService instances,
            CustomerService customers,
            LicenseService licenses,
            EntitlementService entitlements,
            AuditService audit,
            ObjectMapper json,
            RuntimeClientPolicyService clientPolicy,
            @Value("${cc.security.agent-clock-skew:PT5M}") Duration clockSkew) {
        this.store = store;
        this.instances = instances;
        this.customers = customers;
        this.licenses = licenses;
        this.entitlements = entitlements;
        this.audit = audit;
        this.json = json;
        this.clientPolicy = clientPolicy;
        this.clockSkew = clockSkew;
    }

    @Transactional
    public EnrollResult enroll(
            String rawToken,
            String machineFingerprint,
            String publicKey,
            String appVersion,
            String platform,
            String hostname) {
        String tokenValue = EnrollmentTokens.normalize(rawToken);
        if (!EnrollmentTokens.isWellFormed(tokenValue)) {
            throw invalidToken();
        }
        try {
            Ed25519Keys.decodePublicKey(publicKey);
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Invalid installation public key");
        }
        Optional<EnrollmentToken> found = store.findTokenByHash(EnrollmentTokens.hash(tokenValue));
        if (found.isEmpty()) {
            throw invalidToken();
        }
        EnrollmentToken token = found.get();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        if (!"ACTIVE".equals(token.status()) || !token.expiresAt().isAfter(now)) {
            throw invalidToken();
        }
        ManagedInstance instance = instances.require(token.instanceId());
        if ("REVOKED".equals(instance.status()) || "DISABLED".equals(instance.status())) {
            throw invalidToken();
        }
        if (store.consumeToken(token.id(), now) != 1) {
            throw invalidToken();
        }
        UUID installationId = UUID.randomUUID();
        Installation installation = new Installation(
                installationId,
                instance.id(),
                machineFingerprint.trim(),
                publicKey.trim(),
                appVersion.trim(),
                platform.trim(),
                hostname == null || hostname.isBlank() ? null : hostname.trim(),
                "ACTIVE",
                now,
                null,
                null,
                null,
                null,
                null);
        store.insertInstallation(installation);
        store.activatePendingInstance(instance.id(), now);
        PlatformCustomer customer = customers.require(instance.customerId());
        audit.append(
                "AGENT",
                installationId.toString(),
                "INSTALLATION_ENROLLED",
                "INSTALLATION",
                installationId.toString(),
                Map.of("instanceId", instance.id().toString(), "tokenId", token.id().toString()));
        return new EnrollResult(
                installationId,
                instance.id(),
                new ClientRef(customer.id(), customer.name()),
                instance.editionCode(),
                instance.environment(),
                clientPolicy.current());
    }

    @Transactional
    public Installation authenticate(HttpServletRequest http, byte[] rawBody) {
        String installationHeader = http.getHeader("X-Installation-Id");
        String timestampHeader = http.getHeader("X-Request-Timestamp");
        String signatureHeader = http.getHeader("X-Request-Signature");
        if (installationHeader == null || timestampHeader == null || signatureHeader == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CC.SIGNATURE_INVALID", "Missing agent authentication headers");
        }
        long timestampMs;
        try {
            timestampMs = Long.parseLong(timestampHeader.trim());
        } catch (NumberFormatException e) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CC.SIGNATURE_INVALID", "Invalid request timestamp");
        }
        Instant now = Instant.now();
        long skewMs = Math.abs(now.toEpochMilli() - timestampMs);
        if (skewMs > clockSkew.toMillis()) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "CC.SIGNATURE_TIMESTAMP_SKEW", "Request timestamp outside allowed window");
        }
        UUID installationId;
        try {
            installationId = UUID.fromString(installationHeader.trim());
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CC.INSTALLATION_UNKNOWN", "Unknown installation");
        }
        Installation installation = instances.findInstallation(installationId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.FORBIDDEN, "CC.INSTALLATION_UNKNOWN", "Unknown installation"));
        if (!"ACTIVE".equals(installation.status())) {
            audit.appendAlways(
                    "AGENT",
                    installationId.toString(),
                    "INSTALLATION_AUTH_REJECTED",
                    "INSTALLATION",
                    installationId.toString(),
                    Map.of("reason", "REVOKED"));
            throw new ApiException(HttpStatus.FORBIDDEN, "CC.INSTALLATION_REVOKED", "Installation is revoked");
        }
        byte[] signature = decodeSignature(signatureHeader);
        PublicKey publicKey;
        try {
            publicKey = Ed25519Keys.decodePublicKey(installation.publicKey());
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CC.SIGNATURE_INVALID", "Invalid installation key");
        }
        byte[] message = AgentSignature.messageBytes(
                http.getMethod(), pathWithQuery(http), timestampMs, rawBody == null ? new byte[0] : rawBody);
        if (signature == null || !Ed25519Keys.verify(publicKey, message, signature)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CC.SIGNATURE_INVALID", "Invalid request signature");
        }
        return installation;
    }

    @Transactional
    public HeartbeatResult heartbeat(Installation installation, byte[] rawBody) {
        HeartbeatInput input;
        try {
            input = json.readValue(rawBody == null ? new byte[0] : rawBody, HeartbeatInput.class);
        } catch (Exception e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Malformed heartbeat body");
        }
        if (input == null
                || input.appVersion() == null
                || input.appVersion().isBlank()
                || input.appVersion().length() > 64
                || input.health() == null
                || !HEALTH_VALUES.contains(input.health())
                || input.clockSkewMs() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Invalid heartbeat body");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        store.recordHeartbeat(installation.id(), input.appVersion().trim(), input.health(), input.clockSkewMs(), now);
        store.activatePendingInstance(installation.instanceId(), now);
        audit.append(
                "AGENT",
                installation.id().toString(),
                "INSTALLATION_HEARTBEAT",
                "INSTALLATION",
                installation.id().toString(),
                Map.of("health", input.health()));
        CurrentLicense current = licenses.currentForInstance(installation.instanceId());
        return new HeartbeatResult("ACTIVE", current.state().name(), now);
    }

    @Transactional
    public CurrentLicense currentLicense(Installation installation) {
        CurrentLicense current = licenses.currentForInstance(installation.instanceId());
        audit.append(
                "AGENT",
                installation.id().toString(),
                "LICENSE_PULLED",
                "INSTALLATION",
                installation.id().toString(),
                Map.of("state", current.state().name()));
        return current;
    }

    @Transactional
    public CurrentEntitlement currentEntitlements(Installation installation) {
        CurrentEntitlement current = entitlements.currentForInstance(installation.instanceId());
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("state", current.state().name());
        if (current.assignmentId() != null) {
            metadata.put("assignmentId", current.assignmentId().toString());
        }
        audit.append(
                "AGENT",
                installation.id().toString(),
                "ENTITLEMENTS_PULLED",
                "INSTALLATION",
                installation.id().toString(),
                metadata);
        return current;
    }

    private static byte[] decodeSignature(String header) {
        String value = header.trim();
        try {
            return Base64.getUrlDecoder().decode(value);
        } catch (IllegalArgumentException ignored) {
            // tente le base64 standard
        }
        try {
            return Base64.getDecoder().decode(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String pathWithQuery(HttpServletRequest http) {
        String uri = http.getRequestURI();
        String query = http.getQueryString();
        return query == null || query.isBlank() ? uri : uri + "?" + query;
    }

    private static ApiException invalidToken() {
        return new ApiException(HttpStatus.FORBIDDEN, "CC.ENROLLMENT_TOKEN_INVALID", "Invalid or expired enrollment token");
    }

    public record HeartbeatInput(String appVersion, String health, Long clockSkewMs) {}

    public record HeartbeatResult(String installationStatus, String licenseState, Instant serverTime) {}

    public record ClientRef(UUID id, String name) {}

    public record EnrollResult(
            UUID installationId,
            UUID instanceId,
            ClientRef client,
            String edition,
            String environment,
            RuntimeClientPolicyService.RuntimeClientPolicy clientPolicy) {}
}
