package com.authority.cc.bootstrap.config;

import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.catalina.connector.Connector;
import org.apache.coyote.http11.Http11NioProtocol;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.apache.tomcat.util.net.SSLHostConfigCertificate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Connecteur mTLS dédié aux agents (L26, CC-ADR-036) : TLS mutuel obligatoire, certificat client
 * vérifié contre le truststore qui ne contient que la CA du Control Center. Désactivé quand le
 * port vaut 0 ; échoue au démarrage si la configuration est incomplète.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class AgentMtlsConnectorConfig {

    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> agentMtlsConnector(
            @Value("${cc.agent-pki.mtls-port:0}") int port,
            @Value("${cc.agent-pki.mtls-address:127.0.0.1}") String address,
            @Value("${cc.agent-pki.mtls-keystore:}") String keystoreFile,
            @Value("${cc.agent-pki.mtls-keystore-password:}") String keystorePassword,
            @Value("${cc.agent-pki.mtls-truststore:}") String truststoreFile,
            @Value("${cc.agent-pki.mtls-truststore-password:}") String truststorePassword) {
        return factory -> {
            if (port <= 0) {
                return;
            }
            requireFile(keystoreFile, "CC_AGENT_PKI_MTLS_KEYSTORE");
            requireFile(truststoreFile, "CC_AGENT_PKI_MTLS_TRUSTSTORE");
            if (keystorePassword == null || keystorePassword.isBlank()) {
                throw new IllegalStateException("CC_AGENT_PKI_MTLS_KEYSTORE_PASSWORD is required");
            }
            if (truststorePassword == null || truststorePassword.isBlank()) {
                throw new IllegalStateException("CC_AGENT_PKI_MTLS_TRUSTSTORE_PASSWORD is required");
            }
            Connector connector = new Connector("org.apache.coyote.http11.Http11NioProtocol");
            connector.setPort(port);
            connector.setScheme("https");
            connector.setSecure(true);
            connector.setProperty("address", address);
            Http11NioProtocol protocol = (Http11NioProtocol) connector.getProtocolHandler();
            protocol.setSSLEnabled(true);
            SSLHostConfig host = new SSLHostConfig();
            host.setProtocols("TLSv1.3,TLSv1.2");
            host.setCertificateVerification("require");
            host.setTruststoreFile(truststoreFile);
            host.setTruststorePassword(truststorePassword);
            host.setTruststoreType("PKCS12");
            SSLHostConfigCertificate certificate =
                    new SSLHostConfigCertificate(host, SSLHostConfigCertificate.Type.UNDEFINED);
            certificate.setCertificateKeystoreFile(keystoreFile);
            certificate.setCertificateKeystorePassword(keystorePassword);
            certificate.setCertificateKeystoreType("PKCS12");
            host.addCertificate(certificate);
            protocol.addSslHostConfig(host);
            factory.addAdditionalConnectors(connector);
        };
    }

    private static void requireFile(String value, String variable) {
        if (value == null || value.isBlank() || !Files.isRegularFile(Path.of(value.trim()))) {
            throw new IllegalStateException(variable + " must reference an existing file");
        }
    }
}
