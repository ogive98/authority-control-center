package com.authority.cc.agent.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.authority.cc.agent.application.AgentPkiService.CaView;
import com.authority.cc.agent.application.AgentPkiService.CertificateRequest;
import com.authority.cc.agent.application.AgentPkiService.IdentityView;
import com.authority.cc.agent.application.AgentPkiService.IssuedView;
import com.authority.cc.agent.domain.AgentCertificate;
import com.authority.cc.agent.infrastructure.persistence.AgentCertificateStore;
import com.authority.cc.identity.application.StepUpService;
import com.authority.cc.instances.domain.Installation;
import com.authority.cc.instances.domain.ManagedInstance;
import com.authority.cc.instances.infrastructure.persistence.InstanceStore;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.error.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.ObjectMapper;

class AgentPkiServiceTest {

    private static final int MTLS_PORT = 8444;

    @TempDir
    Path tempDir;

    private final AgentCertificateStore store = mock(AgentCertificateStore.class);
    private final InstanceStore instances = mock(InstanceStore.class);
    private final StepUpService stepUp = mock(StepUpService.class);
    private final OperationService operations = mock(OperationService.class);
    private final AuditService audit = mock(AuditService.class);
    private final ObjectMapper json = mock(ObjectMapper.class);

    private KeyPair caPair;
    private X509Certificate caCertificate;
    private Path caCertFile;
    private Path caKeyFile;

    private final UUID instanceId = UUID.randomUUID();
    private final UUID installationId = UUID.randomUUID();
    private final Installation installation = new Installation(
            installationId,
            instanceId,
            "machine-fingerprint",
            "installation-public-key",
            "1.0.0",
            "windows",
            "poste-01",
            "ACTIVE",
            Instant.now(),
            null,
            null,
            null,
            null,
            null);
    private final ManagedInstance instance = new ManagedInstance(
            instanceId,
            UUID.randomUUID(),
            null,
            "Instance test",
            "pro",
            "production",
            "ACTIVE",
            Instant.now(),
            Instant.now());

    @BeforeEach
    void createCa() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        caPair = generator.generateKeyPair();
        Instant now = Instant.now();
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
                new X500Name("O=Authority Control Center Test,CN=Test CA"),
                BigInteger.valueOf(1),
                Date.from(now.minus(Duration.ofDays(1))),
                Date.from(now.plus(Duration.ofDays(365))),
                new X500Name("O=Authority Control Center Test,CN=Test CA"),
                caPair.getPublic());
        builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(true));
        builder.addExtension(
                Extension.keyUsage, true, new KeyUsage(KeyUsage.keyCertSign | KeyUsage.cRLSign));
        caCertificate = new JcaX509CertificateConverter()
                .getCertificate(builder.build(new JcaContentSignerBuilder("SHA256withECDSA")
                        .build(caPair.getPrivate())));
        caCertFile = tempDir.resolve("ca.crt");
        caKeyFile = tempDir.resolve("ca.key");
        writePem(caCertFile, "CERTIFICATE", caCertificate.getEncoded());
        writePem(caKeyFile, "PRIVATE KEY", caPair.getPrivate().getEncoded());
    }

    private AgentPkiService service(boolean enabled, int mtlsPort) {
        return new AgentPkiService(
                store,
                instances,
                stepUp,
                operations,
                audit,
                json,
                enabled,
                caCertFile.toString(),
                caKeyFile.toString(),
                Duration.ofDays(90),
                mtlsPort);
    }

    @Test
    void caIsExposedAndDisabledServiceFailsClosed() throws Exception {
        CaView view = service(true, 0).ca();
        assertEquals(caCertificate.getSubjectX500Principal().getName(), view.subjectDn());
        assertTrue(view.certificatePem().contains("BEGIN CERTIFICATE"));
        assertEquals(64, view.fingerprintSha256().length());

        ApiException disabled = assertThrows(ApiException.class, () -> service(false, 0).ca());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, disabled.status());
        assertEquals("CC.AGENT_PKI_DISABLED", disabled.code());
    }

    @Test
    void mismatchedCaKeyFailsFast() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        writePem(caKeyFile, "PRIVATE KEY", generator.generateKeyPair().getPrivate().getEncoded());

        IllegalStateException failure =
                assertThrows(IllegalStateException.class, () -> service(true, 0).ca());
        assertTrue(failure.getMessage().contains("does not match"));
    }

    @Test
    void issuesClientCertificateSignedByCaAndRotatesPrevious() throws Exception {
        when(instances.findInstanceById(instanceId)).thenReturn(Optional.of(instance));
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair agentPair = generator.generateKeyPair();
        String spki = Base64.getEncoder().encodeToString(agentPair.getPublic().getEncoded());
        UUID previousId = UUID.randomUUID();
        AgentCertificate previous = new AgentCertificate(
                previousId,
                installationId,
                "AA",
                "O=Authority Control Center,OU=Agent,CN=" + installationId,
                "pem",
                "fp",
                "ACTIVE",
                Instant.now().minus(Duration.ofDays(30)),
                Instant.now().plus(Duration.ofDays(60)),
                null,
                null);
        when(store.findActiveByInstallation(installationId)).thenReturn(Optional.of(previous));
        when(json.readValue(any(byte[].class), eq(CertificateRequest.class)))
                .thenReturn(new CertificateRequest(spki));

        IssuedView issued = service(true, 0).issue(installation, new byte[] {1});

        assertEquals(installationId, issued.installationId());
        assertEquals(previousId, issued.rotatedCertificateId());
        assertEquals(64, issued.fingerprintSha256().length());
        assertEquals("O=Authority Control Center,OU=Agent,CN=" + installationId, issued.subjectDn());
        verify(store).revoke(eq(previousId), any(), eq("ROTATED"));
        verify(store)
                .insert(
                        any(UUID.class),
                        eq(installationId),
                        eq(issued.serialNumber()),
                        eq(issued.subjectDn()),
                        eq(spki),
                        eq(issued.certificatePem()),
                        eq(issued.fingerprintSha256()),
                        any(),
                        eq(issued.expiresAt()));
        verify(audit)
                .append(
                        eq("AGENT"),
                        eq(installationId.toString()),
                        eq("AGENT_CERTIFICATE_ISSUED"),
                        eq("INSTALLATION"),
                        eq(installationId.toString()),
                        any());

        X509Certificate leaf = parse(issued.certificatePem());
        assertEquals(-1, leaf.getBasicConstraints());
        assertTrue(leaf.getKeyUsage()[0]);
        assertTrue(leaf.getExtendedKeyUsage().contains("1.3.6.1.5.5.7.3.2"));
        assertEquals(caCertificate.getSubjectX500Principal(), leaf.getIssuerX500Principal());
        leaf.verify(caCertificate.getPublicKey());
        assertEquals(agentPair.getPublic(), leaf.getPublicKey());
    }

    @Test
    void rejectsKeyThatIsNotEcP256() throws Exception {
        when(instances.findInstanceById(instanceId)).thenReturn(Optional.of(instance));
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp384r1"));
        String spki = Base64.getEncoder()
                .encodeToString(generator.generateKeyPair().getPublic().getEncoded());
        when(json.readValue(any(byte[].class), eq(CertificateRequest.class)))
                .thenReturn(new CertificateRequest(spki));

        ApiException failure = assertThrows(
                ApiException.class, () -> service(true, 0).issue(installation, new byte[] {1}));
        assertEquals(HttpStatus.BAD_REQUEST, failure.status());
        assertEquals("CC.VALIDATION_FAILED", failure.code());
        verify(store, never()).insert(any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void rejectsRevokedInstallationAtIssuance() {
        Installation revoked = new Installation(
                installationId, instanceId, "m", "k", "1.0.0", "windows", null, "REVOKED",
                Instant.now(), null, null, null, Instant.now(), "REVOKED");
        ApiException failure =
                assertThrows(ApiException.class, () -> service(true, 0).issue(revoked, new byte[] {1}));
        assertEquals(HttpStatus.FORBIDDEN, failure.status());
        assertEquals("CC.INSTALLATION_REVOKED", failure.code());
    }

    @Test
    void mtlsIdentityAcceptsRegisteredActiveCertificate() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair agentPair = generator.generateKeyPair();
        String spki = Base64.getEncoder().encodeToString(agentPair.getPublic().getEncoded());
        when(instances.findInstanceById(instanceId)).thenReturn(Optional.of(instance));
        when(json.readValue(any(byte[].class), eq(CertificateRequest.class)))
                .thenReturn(new CertificateRequest(spki));
        IssuedView issued = service(true, MTLS_PORT).issue(installation, new byte[] {1});
        X509Certificate leaf = parse(issued.certificatePem());

        AgentCertificate record = new AgentCertificate(
                issued.certificateId(),
                installationId,
                issued.serialNumber(),
                issued.subjectDn(),
                issued.certificatePem(),
                issued.fingerprintSha256(),
                "ACTIVE",
                issued.issuedAt(),
                issued.expiresAt(),
                null,
                null);
        when(store.findByFingerprint(issued.fingerprintSha256())).thenReturn(Optional.of(record));
        when(instances.findInstallationById(installationId)).thenReturn(Optional.of(installation));

        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getLocalPort()).thenReturn(MTLS_PORT);
        when(request.getAttribute("jakarta.servlet.request.X509Certificate"))
                .thenReturn(new X509Certificate[] {leaf});

        IdentityView identity = service(true, MTLS_PORT).authenticate(request);

        assertEquals(installationId, identity.installationId());
        assertEquals(instanceId, identity.instanceId());
        assertEquals(issued.certificateId(), identity.certificateId());
        assertEquals("ACTIVE", identity.certificateStatus());
    }

    @Test
    void mtlsIdentityRejectsRevokedCertificateAndPlainPort() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        X509Certificate presented = selfSigned(generator.generateKeyPair());
        String fingerprint = com.authority.cc.shared.crypto.Hashing.sha256Hex(presented.getEncoded());
        AgentCertificate revoked = new AgentCertificate(
                UUID.randomUUID(),
                installationId,
                "BB",
                "subject",
                "pem",
                fingerprint,
                "REVOKED",
                Instant.now().minus(Duration.ofDays(10)),
                Instant.now().plus(Duration.ofDays(10)),
                Instant.now(),
                "OPERATOR");
        when(store.findByFingerprint(fingerprint)).thenReturn(Optional.of(revoked));
        X509Certificate[] chain = new X509Certificate[] {presented};
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getLocalPort()).thenReturn(MTLS_PORT);
        when(request.getAttribute("jakarta.servlet.request.X509Certificate")).thenReturn(chain);

        ApiException onPlainPort = assertThrows(
                ApiException.class, () -> service(true, MTLS_PORT).authenticate(mock(HttpServletRequest.class)));
        assertEquals(HttpStatus.NOT_FOUND, onPlainPort.status());

        ApiException rejected =
                assertThrows(ApiException.class, () -> service(true, MTLS_PORT).authenticate(request));
        assertEquals(HttpStatus.FORBIDDEN, rejected.status());
        assertEquals("CC.AGENT_CERTIFICATE_REVOKED", rejected.code());

        HttpServletRequest noCertificate = mock(HttpServletRequest.class);
        when(noCertificate.getLocalPort()).thenReturn(MTLS_PORT);
        ApiException required = assertThrows(
                ApiException.class, () -> service(true, MTLS_PORT).authenticate(noCertificate));
        assertEquals("CC.AGENT_CERTIFICATE_REQUIRED", required.code());
    }

    private static X509Certificate selfSigned(KeyPair pair) throws Exception {
        Instant now = Instant.now();
        X500Name name = new X500Name("CN=self");
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
                name,
                BigInteger.valueOf(2),
                Date.from(now.minus(Duration.ofDays(1))),
                Date.from(now.plus(Duration.ofDays(1))),
                name,
                pair.getPublic());
        return new JcaX509CertificateConverter()
                .getCertificate(builder.build(new JcaContentSignerBuilder("SHA256withECDSA")
                        .build(pair.getPrivate())));
    }

    private static void writePem(Path file, String label, byte[] der) throws Exception {
        String body = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                .encodeToString(der);
        Files.writeString(
                file,
                "-----BEGIN " + label + "-----\n" + body + "\n-----END " + label + "-----\n",
                StandardCharsets.UTF_8);
    }

    private static X509Certificate parse(String pem) throws Exception {
        byte[] der = Base64.getMimeDecoder().decode(
                pem.replace("-----BEGIN CERTIFICATE-----", "").replace("-----END CERTIFICATE-----", ""));
        return (X509Certificate) java.security.cert.CertificateFactory.getInstance("X.509")
                .generateCertificate(new java.io.ByteArrayInputStream(der));
    }
}
