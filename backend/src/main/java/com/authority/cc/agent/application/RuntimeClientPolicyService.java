package com.authority.cc.agent.application;

import java.util.List;
import org.springframework.stereotype.Service;

/**
 * Politique serveur opposable au client runtime : protection OS/TPM de la clé
 * d'installation, stockage atomique et UX d'enrôlement (L25, CC-ADR-035).
 */
@Service
public class RuntimeClientPolicyService {

    private static final RuntimeClientPolicy POLICY = new RuntimeClientPolicy(
            1,
            "ed25519",
            new KeyProtection(
                    "OS_KEYSTORE_OR_TPM",
                    List.of("WINDOWS_DPAPI", "MACOS_KEYCHAIN", "LINUX_SECRET_SERVICE", "TPM2"),
                    false),
            new CachePolicy(1, true, "0600", "0700", false),
            new Enrollment(true, true, true, "ENV_OR_FILE"));

    public RuntimeClientPolicy current() {
        return POLICY;
    }

    public record RuntimeClientPolicy(
            int version,
            String keyAlgorithm,
            KeyProtection keyProtection,
            CachePolicy cache,
            Enrollment enrollment) {}

    public record KeyProtection(
            String requirement,
            List<String> acceptedProviders,
            boolean softwareFallbackAllowed) {}

    public record CachePolicy(
            int version,
            boolean atomic,
            String fileMode,
            String directoryMode,
            boolean plaintextSecretsAllowed) {}

    public record Enrollment(
            boolean tokenSingleUse,
            boolean requiresMachineFingerprint,
            boolean publicKeyOnly,
            String tokenTransport) {}
}
