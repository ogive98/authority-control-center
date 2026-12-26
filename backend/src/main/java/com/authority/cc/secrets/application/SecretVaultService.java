package com.authority.cc.secrets.application;

import com.authority.cc.identity.application.MfaSecretRotationService;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.StepUpService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.licensing.application.SigningKeyService;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.operations.domain.Operation;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.crypto.ChallengeTokenService;
import com.authority.cc.shared.crypto.Hashing;
import com.authority.cc.shared.crypto.SecretReference;
import com.authority.cc.shared.error.ApiException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Coffre de secrets : références opaques, statut et rotation en ligne (L22, CC-ADR-032). */
@Service
public class SecretVaultService {

    private static final Logger log = LoggerFactory.getLogger(SecretVaultService.class);

    private static final String OPERATION_TYPE = "SECRET_ROTATE";
    private static final String AUDIT_ACTION = "SECRET_ROTATED";
    private static final String MFA_KEY = "mfa-encryption-key";
    private static final String CHALLENGE_KEY = "mfa-challenge-secret";
    private static final String SIGNING_KEY = "signing-master-key";

    private final StepUpService stepUp;
    private final OperationService operations;
    private final AuditService audit;
    private final MfaSecretRotationService mfaRotation;
    private final ChallengeTokenService challengeTokens;
    private final SigningKeyService signingKeys;
    private final Map<String, String> rawReferences;
    private final String mfaPreviousReference;
    private final String signingPreviousReference;
    private final boolean requireOpaque;

    public SecretVaultService(
            StepUpService stepUp,
            OperationService operations,
            AuditService audit,
            MfaSecretRotationService mfaRotation,
            ChallengeTokenService challengeTokens,
            SigningKeyService signingKeys,
            @Value("${cc.security.mfa-encryption-key:}") String mfaKey,
            @Value("${cc.security.mfa-encryption-key-previous:}") String mfaPreviousKey,
            @Value("${cc.security.mfa-challenge-secret:}") String challengeSecret,
            @Value("${cc.security.signing-master-key:}") String signingMasterKey,
            @Value("${cc.security.signing-master-key-previous:}") String signingPreviousKey,
            @Value("${cc.secret-vault.require-opaque:false}") boolean requireOpaque) {
        this.stepUp = stepUp;
        this.operations = operations;
        this.audit = audit;
        this.mfaRotation = mfaRotation;
        this.challengeTokens = challengeTokens;
        this.signingKeys = signingKeys;
        this.mfaPreviousReference = mfaPreviousKey;
        this.signingPreviousReference = signingPreviousKey;
        this.requireOpaque = requireOpaque;
        Map<String, String> references = new LinkedHashMap<>();
        references.put(MFA_KEY, mfaKey);
        references.put(CHALLENGE_KEY, challengeSecret);
        references.put(SIGNING_KEY, signingMasterKey);
        this.rawReferences = Map.copyOf(references);
    }

    public SecretVaultStatus status(OperatorPrincipal principal) {
        OperatorGuard.requireAdmin(principal);
        List<SecretView> secrets = new ArrayList<>();
        secrets.add(view(MFA_KEY, rawReferences.get(MFA_KEY), hasReference(mfaPreviousReference)));
        secrets.add(view(CHALLENGE_KEY, rawReferences.get(CHALLENGE_KEY), false));
        secrets.add(view(SIGNING_KEY, rawReferences.get(SIGNING_KEY), hasReference(signingPreviousReference)));
        return new SecretVaultStatus(Instant.now().truncatedTo(ChronoUnit.MICROS), requireOpaque, secrets);
    }

    @Transactional
    public synchronized SecretRotationView rotate(
            OperatorPrincipal principal, String name, String reason, String stepUpCode, String idempotencyKey) {
        OperatorGuard.requireAdmin(principal);
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.IDEMPOTENCY_REQUIRED", "Idempotency-Key header is required");
        }
        String key = idempotencyKey.trim();
        var existing = operations.findByIdempotencyKey(key);
        if (existing.isPresent()) {
            Operation operation = existing.get();
            if (!OPERATION_TYPE.equals(operation.operationType()) || !name.equals(operation.targetId())) {
                throw new ApiException(
                        HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotency key already used for another operation");
            }
            SecretRotationView replay = replayView(name, operation);
            if (replay == null) {
                throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Replay target is unavailable");
            }
            return replay;
        }
        String raw = rawReferences.get(name);
        if (raw == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Secret not found");
        }
        SecretReference reference;
        try {
            reference = SecretReference.resolve(name, raw);
        } catch (IllegalStateException e) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.SECRET_PROVIDER_READONLY", "Secret is not backed by a writable file");
        }
        if (!reference.writable()) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.SECRET_PROVIDER_READONLY", "Secret is not backed by a writable file");
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);

        String beforeFingerprint = reference.fingerprint();
        byte[] newKeyBytes = Hashing.randomBytes(32);
        String newSecret = Base64.getEncoder().encodeToString(newKeyBytes);
        String afterFingerprint = SecretReference.fingerprint(newSecret);
        Path path = Path.of(reference.location());
        byte[] previousFileBytes = readFileBytes(path);
        writeFileBytes(path, (newSecret + "\n").getBytes(StandardCharsets.UTF_8));
        try {
            Operation operation = operations.record(
                    OPERATION_TYPE,
                    "SECRET",
                    name,
                    principal.operatorId(),
                    reason,
                    "L2",
                    key,
                    "secret-rotation:" + name + ":" + beforeFingerprint + ":" + afterFingerprint);
            Map<String, String> metadata = new LinkedHashMap<>();
            metadata.put("secret", name);
            metadata.put("provider", "FILE");
            metadata.put("fingerprintBefore", beforeFingerprint);
            metadata.put("fingerprintAfter", afterFingerprint);
            metadata.put("operationId", operation.id().toString());
            audit.append("OPERATOR", principal.operatorId().toString(), AUDIT_ACTION, "SECRET", name, metadata);
            switch (name) {
                case MFA_KEY -> mfaRotation.rotateToNewKey(newKeyBytes);
                case CHALLENGE_KEY -> challengeTokens.rotate(newKeyBytes);
                case SIGNING_KEY -> signingKeys.reencryptWithNewMasterKey(newKeyBytes);
                default -> throw new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Secret not found");
            }
            return new SecretRotationView(name, "FILE", beforeFingerprint, afterFingerprint, operation.id(), false);
        } catch (RuntimeException e) {
            restoreFile(path, previousFileBytes);
            throw e;
        }
    }

    private SecretView view(String name, String raw, boolean previousConfigured) {
        String provider = "LITERAL";
        boolean present = false;
        boolean opaque = false;
        boolean writable = false;
        String fingerprint = null;
        if (hasReference(raw)) {
            String trimmed = raw.trim();
            if (trimmed.startsWith("file:")) {
                provider = "FILE";
            } else if (trimmed.startsWith("env:")) {
                provider = "ENV";
            }
            opaque = !"LITERAL".equals(provider);
            writable = "FILE".equals(provider);
            try {
                SecretReference reference = SecretReference.resolve(name, trimmed);
                present = !reference.value().isBlank();
                fingerprint = present ? reference.fingerprint() : null;
            } catch (IllegalStateException e) {
                present = false;
            }
        }
        return new SecretView(name, provider, opaque, present, writable, fingerprint, previousConfigured);
    }

    private static boolean hasReference(String raw) {
        return raw != null && !raw.isBlank();
    }

    private static SecretRotationView replayView(String name, Operation operation) {
        String reference = operation.resultReference();
        String prefix = "secret-rotation:" + name + ":";
        if (reference == null || !reference.startsWith(prefix)) {
            return null;
        }
        String[] parts = reference.substring(prefix.length()).split(":");
        if (parts.length != 2 || parts[0].isBlank() || parts[1].isBlank()) {
            return null;
        }
        return new SecretRotationView(name, "FILE", parts[0], parts[1], operation.id(), true);
    }

    private static byte[] readFileBytes(Path path) {
        try {
            return Files.readAllBytes(path);
        } catch (IOException e) {
            throw new ApiException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "CC.SECRET_ROTATION_FAILED",
                    "Secret file could not be read");
        }
    }

    private static void restoreFile(Path path, byte[] previousBytes) {
        if (previousBytes == null) {
            return;
        }
        try {
            writeFileBytes(path, previousBytes);
        } catch (RuntimeException e) {
            log.warn("Secret file restore failed after rotation error: {}", e.getClass().getSimpleName());
        }
    }

    private static void writeFileBytes(Path path, byte[] content) {
        Path target = path.toAbsolutePath();
        Path directory = target.getParent();
        if (directory == null) {
            throw new ApiException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "CC.SECRET_ROTATION_FAILED",
                    "Secret file could not be written");
        }
        Path temp = null;
        try {
            temp = Files.createTempFile(directory, ".cc-secret-", ".tmp");
            Files.write(temp, content);
            restrictPermissions(temp);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            temp = null;
        } catch (IOException | RuntimeException e) {
            throw new ApiException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "CC.SECRET_ROTATION_FAILED",
                    "Secret file could not be written");
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // fichier temporaire best-effort
                }
            }
        }
    }

    private static void restrictPermissions(Path file) {
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException | IOException ignored) {
            // système de fichiers sans permissions POSIX
        }
    }

    public record SecretView(
            String name,
            String provider,
            boolean opaque,
            boolean present,
            boolean writable,
            String fingerprint,
            boolean previousConfigured) {}

    public record SecretVaultStatus(Instant generatedAt, boolean requireOpaque, List<SecretView> secrets) {}

    public record SecretRotationView(
            String name,
            String provider,
            String previousFingerprint,
            String newFingerprint,
            java.util.UUID operationId,
            boolean replayed) {}
}
