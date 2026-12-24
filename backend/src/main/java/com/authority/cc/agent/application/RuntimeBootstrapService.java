package com.authority.cc.agent.application;

import com.authority.cc.agent.domain.RuntimeBootstrapDocuments;
import com.authority.cc.customers.application.CustomerService;
import com.authority.cc.customers.domain.PlatformCustomer;
import com.authority.cc.entitlements.application.EntitlementService;
import com.authority.cc.entitlements.application.EntitlementService.CurrentEntitlement;
import com.authority.cc.instances.application.InstanceService;
import com.authority.cc.instances.domain.Installation;
import com.authority.cc.instances.domain.ManagedInstance;
import com.authority.cc.licensing.application.LicenseService;
import com.authority.cc.licensing.application.LicenseService.CurrentLicense;
import com.authority.cc.licensing.application.SigningKeyService;
import com.authority.cc.licensing.infrastructure.persistence.SigningKeyStore.SigningKeyRecord;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.error.ApiException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Assemble et signe le bundle de démarrage automatique d'une installation (L16, CC-ADR-026). */
@Service
public class RuntimeBootstrapService {

    private final InstanceService instances;
    private final CustomerService customers;
    private final LicenseService licenses;
    private final EntitlementService entitlements;
    private final SigningKeyService signingKeys;
    private final AuditService audit;
    private final Duration refreshAfterTtl;
    private final Duration offlineTtl;

    public RuntimeBootstrapService(
            InstanceService instances,
            CustomerService customers,
            LicenseService licenses,
            EntitlementService entitlements,
            SigningKeyService signingKeys,
            AuditService audit,
            @Value("${cc.runtime.bootstrap-refresh-after:PT15M}") Duration refreshAfterTtl,
            @Value("${cc.runtime.bootstrap-offline-ttl:PT24H}") Duration offlineTtl) {
        this.instances = instances;
        this.customers = customers;
        this.licenses = licenses;
        this.entitlements = entitlements;
        this.signingKeys = signingKeys;
        this.audit = audit;
        this.refreshAfterTtl = refreshAfterTtl;
        this.offlineTtl = offlineTtl;
    }

    @Transactional(noRollbackFor = ApiException.class)
    public RuntimeBootstrap current(Installation installation) {
        ManagedInstance instance = instances.find(installation.instanceId())
                .orElseThrow(() -> refuse(installation, "INSTANCE_INACTIVE", "Instance is not active"));
        if (!"ACTIVE".equals(instance.status())) {
            throw refuse(installation, "INSTANCE_INACTIVE", "Instance is not active");
        }
        PlatformCustomer customer = customers.findById(instance.customerId())
                .orElseThrow(() -> refuse(installation, "CUSTOMER_INACTIVE", "Customer is not active"));
        if (!"ACTIVE".equals(customer.status())) {
            throw refuse(installation, "CUSTOMER_INACTIVE", "Customer is not active");
        }

        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        CurrentLicense currentLicense = licenses.currentForInstance(instance.id());
        CurrentEntitlement currentEntitlement = entitlements.currentForInstance(instance.id());
        String licenseDocumentHash = RuntimeBootstrapDocuments.documentHashOf(currentLicense.document());
        String entitlementDocumentHash = RuntimeBootstrapDocuments.documentHashOf(currentEntitlement.document());
        Instant offlineCacheUntil = now.plus(offlineTtl);
        Instant refreshAfter = now.plus(refreshAfterTtl);
        if (refreshAfter.isAfter(offlineCacheUntil)) {
            refreshAfter = offlineCacheUntil;
        }

        Map<String, Object> payload = RuntimeBootstrapDocuments.payload(
                installation.id(),
                instance.id(),
                customer.id(),
                instance.editionCode(),
                instance.environment(),
                currentLicense.state().name(),
                currentEntitlement.state().name(),
                licenseDocumentHash,
                entitlementDocumentHash,
                now,
                refreshAfter,
                offlineCacheUntil);
        SigningKeyRecord key = signingKeys.current();
        RuntimeBootstrapDocuments.Signed signed = RuntimeBootstrapDocuments.sign(
                payload, key.keyId(), Ed25519Keys.decodePrivateKey(key.privateKey()));

        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("licenseState", currentLicense.state().name());
        metadata.put("entitlementState", currentEntitlement.state().name());
        metadata.put("edition", instance.editionCode());
        metadata.put("keyId", key.keyId());
        metadata.put("offlineCacheUntil", offlineCacheUntil.toString());
        audit.append(
                "AGENT",
                installation.id().toString(),
                "RUNTIME_BOOTSTRAP_PULLED",
                "INSTALLATION",
                installation.id().toString(),
                metadata);

        return new RuntimeBootstrap(
                now,
                installation,
                instance,
                customer,
                currentLicense,
                currentEntitlement,
                new SigningInfo(key.algorithm(), key.keyId(), key.publicKey()),
                signed.document());
    }

    private ApiException refuse(Installation installation, String reason, String message) {
        audit.appendAlways(
                "AGENT",
                installation.id().toString(),
                "RUNTIME_BOOTSTRAP_REFUSED",
                "INSTALLATION",
                installation.id().toString(),
                Map.of("reason", reason));
        String code = "INSTANCE_INACTIVE".equals(reason) ? "CC.INSTANCE_INACTIVE" : "CC.CUSTOMER_INACTIVE";
        return new ApiException(HttpStatus.FORBIDDEN, code, message);
    }

    public record SigningInfo(String algorithm, String keyId, String publicKey) {}

    public record RuntimeBootstrap(
            Instant serverTime,
            Installation installation,
            ManagedInstance instance,
            PlatformCustomer customer,
            CurrentLicense license,
            CurrentEntitlement entitlement,
            SigningInfo signing,
            Map<String, Object> bundle) {}
}
