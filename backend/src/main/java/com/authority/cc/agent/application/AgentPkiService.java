package com.authority.cc.agent.application;

import com.authority.cc.agent.domain.AgentCertificate;
import com.authority.cc.agent.infrastructure.persistence.AgentCertificateStore;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.StepUpService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.instances.domain.Installation;
import com.authority.cc.instances.domain.ManagedInstance;
import com.authority.cc.instances.infrastructure.persistence.InstanceStore;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.crypto.Hashing;
import com.authority.cc.shared.error.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.StringReader;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateNotYetValidException;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.ExtendedKeyUsage;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.openssl.PEMKeyPair;
import org.bouncycastle.openssl.PEMParser;
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * Autorité de certification du Control Center (L26, CC-ADR-036) : émet un certificat X.509
 * par installation à partir d'une clé EC P-256 fournie par l'agent, fait tourner l'ancien
 * certificat actif, révoque à la demande de l'opérateur et vérifie le certificat présenté
 * en mTLS à chaque requête (révocation immédiate). La clé privée de la CA reste hors base,
 * dans un fichier protégé par l'OS (R-12).
 */
@Service
public class AgentPkiService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String X509_REQUEST_ATTRIBUTE = "jakarta.servlet.request.X509Certificate";
    private static final int MAX_SPKI_LENGTH = 2048;

    private final AgentCertificateStore store;
    private final InstanceStore instances;
    private final StepUpService stepUp;
    private final OperationService operations;
    private final AuditService audit;
    private final ObjectMapper json;
    private final boolean enabled;
    private final Path caCertificateFile;
    private final Path caPrivateKeyFile;
    private final Duration certificateValidity;
    private final int mtlsPort;

    private volatile CaMaterial ca;

    public AgentPkiService(
            AgentCertificateStore store,
            InstanceStore instances,
            StepUpService stepUp,
            OperationService operations,
            AuditService audit,
            ObjectMapper json,
            @Value("${cc.agent-pki.enabled:false}") boolean enabled,
            @Value("${cc.agent-pki.ca-certificate:}") String caCertificateFile,
            @Value("${cc.agent-pki.ca-private-key:}") String caPrivateKeyFile,
            @Value("${cc.agent-pki.certificate-validity:P90D}") Duration certificateValidity,
            @Value("${cc.agent-pki.mtls-port:0}") int mtlsPort) {
        this.store = store;
        this.instances = instances;
        this.stepUp = stepUp;
        this.operations = operations;
        this.audit = audit;
        this.json = json;
        this.enabled = enabled;
        this.caCertificateFile = caCertificateFile == null || caCertificateFile.isBlank()
                ? null
                : Path.of(caCertificateFile.trim());
        this.caPrivateKeyFile = caPrivateKeyFile == null || caPrivateKeyFile.isBlank()
                ? null
                : Path.of(caPrivateKeyFile.trim());
        this.certificateValidity = certificateValidity;
        this.mtlsPort = mtlsPort;
    }

    public boolean enabled() {
        return enabled;
    }

    public int mtlsPort() {
        return mtlsPort;
    }

    public CaView ca() {
        X509Certificate certificate = caMaterial().certificate();
        return new CaView(
                toPem(certificate),
                fingerprint(certificate),
                certificate.getSubjectX500Principal().getName(),
                certificate.getNotBefore().toInstant(),
                certificate.getNotAfter().toInstant());
    }

    @Transactional
    public IssuedView issue(Installation installation, byte[] rawBody) {
        CaMaterial authority = caMaterial();
        if (!"ACTIVE".equals(installation.status())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CC.INSTALLATION_REVOKED", "Installation is revoked");
        }
        ManagedInstance instance = instances.findInstanceById(installation.instanceId())
                .orElseThrow(() -> new ApiException(
                        HttpStatus.FORBIDDEN, "CC.INSTALLATION_UNKNOWN", "Unknown installation"));
        if ("REVOKED".equals(instance.status()) || "DISABLED".equals(instance.status())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CC.INSTANCE_INACTIVE", "Instance is not active");
        }
        PublicKey agentKey = decodeEcKey(readPublicKeySpki(rawBody));
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant notBefore = now.minus(Duration.ofMinutes(5));
        Instant expiresAt = now.plus(certificateValidity);
        BigInteger serial = new BigInteger(96, RANDOM).setBit(95);
        String subjectDn = "O=Authority Control Center,OU=Agent,CN=" + installation.id();
        try {
            JcaX509ExtensionUtils extensions = new JcaX509ExtensionUtils();
            JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
                    authority.certificate(),
                    serial,
                    Date.from(notBefore),
                    Date.from(expiresAt),
                    new X500Name(subjectDn),
                    agentKey);
            builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(false));
            builder.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.digitalSignature));
            builder.addExtension(
                    Extension.extendedKeyUsage, false, new ExtendedKeyUsage(KeyPurposeId.id_kp_clientAuth));
            builder.addExtension(
                    Extension.subjectKeyIdentifier, false, extensions.createSubjectKeyIdentifier(agentKey));
            builder.addExtension(
                    Extension.authorityKeyIdentifier,
                    false,
                    extensions.createAuthorityKeyIdentifier(authority.certificate()));
            builder.addExtension(
                    Extension.subjectAlternativeName,
                    false,
                    new GeneralNames(new GeneralName(
                            GeneralName.uniformResourceIdentifier, "urn:authority:installation:" + installation.id())));
            ContentSigner signer =
                    new JcaContentSignerBuilder("SHA256withECDSA").build(authority.privateKey());
            X509Certificate certificate = new JcaX509CertificateConverter()
                    .getCertificate(builder.build(signer));
            certificate.verify(authority.certificate().getPublicKey());
            String certificatePem = toPem(certificate);
            String certificateFingerprint = fingerprint(certificate);
            Optional<AgentCertificate> previous = store.findActiveByInstallation(installation.id());
            if (previous.isPresent()) {
                store.revoke(previous.get().id(), now, "ROTATED");
            }
            UUID certificateId = UUID.randomUUID();
            String serialHex = serial.toString(16).toUpperCase();
            store.insert(
                    certificateId,
                    installation.id(),
                    serialHex,
                    subjectDn,
                    Base64.getEncoder().encodeToString(agentKey.getEncoded()),
                    certificatePem,
                    certificateFingerprint,
                    now,
                    expiresAt);
            Map<String, String> metadata = new LinkedHashMap<>();
            metadata.put("certificateId", certificateId.toString());
            metadata.put("serialNumber", serialHex);
            metadata.put("fingerprint", certificateFingerprint);
            metadata.put("expiresAt", expiresAt.toString());
            previous.ifPresent(value -> metadata.put("rotatedCertificateId", value.id().toString()));
            audit.append(
                    "AGENT",
                    installation.id().toString(),
                    "AGENT_CERTIFICATE_ISSUED",
                    "INSTALLATION",
                    installation.id().toString(),
                    metadata);
            return new IssuedView(
                    certificateId,
                    installation.id(),
                    installation.instanceId(),
                    serialHex,
                    subjectDn,
                    certificatePem,
                    certificateFingerprint,
                    now,
                    expiresAt,
                    previous.map(AgentCertificate::id).orElse(null),
                    ca());
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Agent certificate issuance failed", e);
        }
    }

    public List<AgentCertificate> list(OperatorPrincipal principal, UUID installationId) {
        OperatorGuard.requireRead(principal);
        requireInstallation(installationId);
        return store.listByInstallation(installationId);
    }

    @Transactional
    public AgentCertificate revoke(
            OperatorPrincipal principal,
            UUID installationId,
            UUID certificateId,
            String reason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.IDEMPOTENCY_REQUIRED", "Idempotency-Key header is required");
        }
        var existing = operations.findByIdempotencyKey(idempotencyKey.trim());
        if (existing.isPresent()) {
            if (!"AGENT_CERTIFICATE_REVOKE".equals(existing.get().operationType())) {
                throw new ApiException(
                        HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotency key already used for another operation");
            }
            return store.findById(UUID.fromString(existing.get().targetId()))
                    .orElseThrow(() -> new ApiException(
                            HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Agent certificate not found"));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        AgentCertificate certificate = store.findById(certificateId)
                .filter(value -> value.installationId().equals(installationId))
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Agent certificate not found"));
        if (!"ACTIVE".equals(certificate.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Agent certificate is not active");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        if (store.revoke(certificateId, now, "OPERATOR") != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Agent certificate status changed concurrently");
        }
        var operation = operations.record(
                "AGENT_CERTIFICATE_REVOKE",
                "AGENT_CERTIFICATE",
                certificateId.toString(),
                principal.operatorId(),
                reason,
                "L2",
                idempotencyKey.trim(),
                "installation:" + installationId);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "AGENT_CERTIFICATE_REVOKED",
                "AGENT_CERTIFICATE",
                certificateId.toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "installationId", installationId.toString(),
                        "serialNumber", certificate.serialNumber()));
        return store.findById(certificateId).orElseThrow();
    }

    /**
     * Vérifie le certificat présenté sur le connecteur mTLS. Réservé au port mTLS configuré :
     * le connecteur HTTP classique reçoit un 404, la révocation est relue en base à chaque requête.
     */
    @Transactional
    public IdentityView authenticate(HttpServletRequest http) {
        if (mtlsPort <= 0 || http.getLocalPort() != mtlsPort) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Not found");
        }
        Object attribute = http.getAttribute(X509_REQUEST_ATTRIBUTE);
        X509Certificate[] chain = attribute instanceof X509Certificate[] certificates ? certificates : null;
        if (chain == null || chain.length == 0) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "CC.AGENT_CERTIFICATE_REQUIRED", "Client certificate required");
        }
        X509Certificate presented = chain[0];
        try {
            presented.checkValidity();
        } catch (CertificateExpiredException e) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "CC.AGENT_CERTIFICATE_EXPIRED", "Client certificate expired");
        } catch (CertificateNotYetValidException e) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "CC.AGENT_CERTIFICATE_EXPIRED", "Client certificate not yet valid");
        }
        String certificateFingerprint;
        try {
            certificateFingerprint = Hashing.sha256Hex(presented.getEncoded());
        } catch (Exception e) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "CC.AGENT_CERTIFICATE_UNKNOWN", "Unknown client certificate");
        }
        AgentCertificate certificate = store.findByFingerprint(certificateFingerprint)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.FORBIDDEN, "CC.AGENT_CERTIFICATE_UNKNOWN", "Unknown client certificate"));
        if (!"ACTIVE".equals(certificate.status())) {
            audit.appendAlways(
                    "AGENT",
                    certificate.installationId().toString(),
                    "AGENT_CERTIFICATE_REJECTED",
                    "AGENT_CERTIFICATE",
                    certificate.id().toString(),
                    Map.of("reason", certificate.status(), "fingerprint", certificateFingerprint));
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "CC.AGENT_CERTIFICATE_REVOKED", "Client certificate is not active");
        }
        Instant now = Instant.now();
        if (!certificate.expiresAt().isAfter(now)) {
            audit.appendAlways(
                    "AGENT",
                    certificate.installationId().toString(),
                    "AGENT_CERTIFICATE_REJECTED",
                    "AGENT_CERTIFICATE",
                    certificate.id().toString(),
                    Map.of("reason", "EXPIRED", "fingerprint", certificateFingerprint));
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "CC.AGENT_CERTIFICATE_EXPIRED", "Client certificate expired");
        }
        Installation installation = instances.findInstallationById(certificate.installationId())
                .orElseThrow(() -> new ApiException(
                        HttpStatus.FORBIDDEN, "CC.INSTALLATION_UNKNOWN", "Unknown installation"));
        if (!"ACTIVE".equals(installation.status())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CC.INSTALLATION_REVOKED", "Installation is revoked");
        }
        ManagedInstance instance = instances.findInstanceById(installation.instanceId())
                .orElseThrow(() -> new ApiException(
                        HttpStatus.FORBIDDEN, "CC.INSTALLATION_UNKNOWN", "Unknown installation"));
        if ("REVOKED".equals(instance.status()) || "DISABLED".equals(instance.status())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CC.INSTANCE_INACTIVE", "Instance is not active");
        }
        audit.append(
                "AGENT",
                installation.id().toString(),
                "AGENT_MTLS_AUTHENTICATED",
                "INSTALLATION",
                installation.id().toString(),
                Map.of(
                        "certificateId", certificate.id().toString(),
                        "serialNumber", certificate.serialNumber(),
                        "fingerprint", certificateFingerprint));
        return new IdentityView(
                installation.id(),
                installation.instanceId(),
                certificate.id(),
                certificate.serialNumber(),
                certificateFingerprint,
                certificate.expiresAt(),
                "ACTIVE",
                installation.status());
    }

    private void requireInstallation(UUID installationId) {
        instances.findInstallationById(installationId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Installation not found"));
    }

    private String readPublicKeySpki(byte[] rawBody) {
        CertificateRequest request;
        try {
            request = json.readValue(rawBody == null ? new byte[0] : rawBody, CertificateRequest.class);
        } catch (Exception e) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Malformed certificate request body");
        }
        if (request == null
                || request.publicKeySpki() == null
                || request.publicKeySpki().isBlank()
                || request.publicKeySpki().length() > MAX_SPKI_LENGTH) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "publicKeySpki is required (EC P-256)");
        }
        return request.publicKeySpki().trim();
    }

    private static PublicKey decodeEcKey(String spkiBase64) {
        PublicKey key;
        try {
            byte[] der = Base64.getDecoder().decode(spkiBase64);
            key = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(der));
        } catch (Exception e) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "publicKeySpki is not a valid EC key");
        }
        if (!(key instanceof ECPublicKey ec)
                || ec.getParams().getCurve().getField().getFieldSize() != 256) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "publicKeySpki must be an EC P-256 key");
        }
        return key;
    }

    private CaMaterial caMaterial() {
        if (!enabled) {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "CC.AGENT_PKI_DISABLED",
                    "Agent PKI is not enabled on this Control Center");
        }
        CaMaterial local = ca;
        if (local != null) {
            return local;
        }
        synchronized (this) {
            if (ca == null) {
                ca = loadCa();
            }
            return ca;
        }
    }

    private CaMaterial loadCa() {
        if (caCertificateFile == null || caPrivateKeyFile == null) {
            throw new IllegalStateException(
                    "CC_AGENT_PKI_CA_CERT_FILE and CC_AGENT_PKI_CA_KEY_FILE are required when agent PKI is enabled");
        }
        try {
            X509Certificate certificate = readCertificate(caCertificateFile);
            PrivateKey privateKey = readPrivateKey(caPrivateKeyFile);
            if (certificate.getBasicConstraints() < 0) {
                throw new IllegalStateException("Agent PKI CA certificate is not a CA (basicConstraints)");
            }
            certificate.checkValidity();
            byte[] probe = new byte[32];
            RANDOM.nextBytes(probe);
            var signature = java.security.Signature.getInstance("SHA256withECDSA");
            signature.initSign(privateKey);
            signature.update(probe);
            byte[] signed = signature.sign();
            signature.initVerify(certificate.getPublicKey());
            signature.update(probe);
            if (!signature.verify(signed)) {
                throw new IllegalStateException("Agent PKI CA private key does not match the CA certificate");
            }
            return new CaMaterial(certificate, privateKey);
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Agent PKI CA material cannot be loaded", e);
        }
    }

    private static X509Certificate readCertificate(Path file) throws Exception {
        String pem = Files.readString(file, StandardCharsets.UTF_8);
        try (PEMParser parser = new PEMParser(new StringReader(pem))) {
            Object object;
            while ((object = parser.readObject()) != null) {
                if (object instanceof X509CertificateHolder holder) {
                    return new JcaX509CertificateConverter().getCertificate(holder);
                }
            }
        }
        throw new IllegalStateException("No X.509 certificate found in " + file.getFileName());
    }

    private static PrivateKey readPrivateKey(Path file) throws Exception {
        String pem = Files.readString(file, StandardCharsets.UTF_8);
        JcaPEMKeyConverter converter = new JcaPEMKeyConverter();
        try (PEMParser parser = new PEMParser(new StringReader(pem))) {
            Object object;
            while ((object = parser.readObject()) != null) {
                if (object instanceof PEMKeyPair keyPair) {
                    return converter.getKeyPair(keyPair).getPrivate();
                }
                if (object instanceof PrivateKeyInfo privateKeyInfo) {
                    return converter.getPrivateKey(privateKeyInfo);
                }
            }
        }
        throw new IllegalStateException("No private key found in " + file.getFileName());
    }

    private static String fingerprint(X509Certificate certificate) {
        try {
            return Hashing.sha256Hex(certificate.getEncoded());
        } catch (Exception e) {
            throw new IllegalStateException("Certificate encoding failed", e);
        }
    }

    private static String toPem(X509Certificate certificate) {
        try {
            String body = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                    .encodeToString(certificate.getEncoded());
            return "-----BEGIN CERTIFICATE-----\n" + body + "\n-----END CERTIFICATE-----\n";
        } catch (Exception e) {
            throw new IllegalStateException("Certificate encoding failed", e);
        }
    }

    private record CaMaterial(X509Certificate certificate, PrivateKey privateKey) {}

    public record CertificateRequest(String publicKeySpki) {}

    public record CaView(
            String certificatePem,
            String fingerprintSha256,
            String subjectDn,
            Instant notBefore,
            Instant notAfter) {}

    public record IssuedView(
            UUID certificateId,
            UUID installationId,
            UUID instanceId,
            String serialNumber,
            String subjectDn,
            String certificatePem,
            String fingerprintSha256,
            Instant issuedAt,
            Instant expiresAt,
            UUID rotatedCertificateId,
            CaView ca) {}

    public record IdentityView(
            UUID installationId,
            UUID instanceId,
            UUID certificateId,
            String serialNumber,
            String fingerprintSha256,
            Instant expiresAt,
            String certificateStatus,
            String installationStatus) {}
}
