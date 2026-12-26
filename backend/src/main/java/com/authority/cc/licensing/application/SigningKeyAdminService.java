package com.authority.cc.licensing.application;

import com.authority.cc.identity.application.ApprovalPendingException;
import com.authority.cc.identity.application.ApprovalService;
import com.authority.cc.identity.application.ApprovalService.ApprovalExecution;
import com.authority.cc.identity.application.ApprovalService.Recorded;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.StepUpService;
import com.authority.cc.identity.domain.ApprovalPolicy;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.licensing.application.SigningKeyService.PublicKeyHistoryItem;
import com.authority.cc.licensing.application.SigningKeyService.Rotation;
import com.authority.cc.licensing.infrastructure.persistence.SigningKeyStore;
import com.authority.cc.licensing.infrastructure.persistence.SigningKeyStore.SigningKeyRecord;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.error.ApiException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Rotation de la paire Ed25519 de signature (R-21, CC-ADR-017 ; double contrôle CC-ADR-021) —
 * réservé au rôle ADMIN.
 */
@Service
public class SigningKeyAdminService {

    private static final String OP_SIGNING_KEY_ROTATE = ApprovalPolicy.OP_SIGNING_KEY_ROTATE;
    private static final String REF_SIGNING_KEY = "signing-key:";

    private final SigningKeyStore store;
    private final SigningKeyService signingKeys;
    private final StepUpService stepUp;
    private final OperationService operations;
    private final ApprovalService approvals;
    private final AuditService audit;

    public SigningKeyAdminService(
            SigningKeyStore store,
            SigningKeyService signingKeys,
            StepUpService stepUp,
            OperationService operations,
            ApprovalService approvals,
            AuditService audit) {
        this.store = store;
        this.signingKeys = signingKeys;
        this.stepUp = stepUp;
        this.operations = operations;
        this.approvals = approvals;
        this.audit = audit;
    }

    public List<PublicKeyHistoryItem> list(OperatorPrincipal principal) {
        OperatorGuard.requireAdmin(principal);
        return signingKeys.publicKeyHistory();
    }

    public SigningKeyService.RotationStatus rotationStatus(OperatorPrincipal principal) {
        OperatorGuard.requireAdmin(principal);
        return signingKeys.rotationStatus();
    }

    @Transactional(noRollbackFor = ApprovalPendingException.class)
    public SigningKeyRotationView rotate(
            OperatorPrincipal principal, String rawReason, String stepUpCode, String idempotencyKey) {
        OperatorGuard.requireAdmin(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        var existing = operations.findByIdempotencyKey(key);
        ApprovalExecution execution = null;
        if (existing.isPresent()) {
            var relaunch = approvals.relaunch(
                    principal, existing.get(), OP_SIGNING_KEY_ROTATE, null, Map.of(), rawReason, stepUpCode);
            if (relaunch.isReplay()) {
                String reference = relaunch.replay().resultReference();
                if (reference == null || !reference.startsWith(REF_SIGNING_KEY)) {
                    throw new ApiException(
                            HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotent operation result is unavailable");
                }
                SigningKeyRecord replayed = store.findByKeyId(reference.substring(REF_SIGNING_KEY.length()))
                        .orElseThrow(() -> new ApiException(
                                HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotent operation result is unavailable"));
                return new SigningKeyRotationView(
                        replayed.keyId(),
                        replayed.algorithm(),
                        replayed.publicKey(),
                        replayed.status(),
                        replayed.createdAt(),
                        null,
                        null);
            }
            execution = relaunch.execution();
        } else {
            stepUp.requireValid(principal.operatorId(), stepUpCode);
        }
        String reason = requireReason(rawReason);
        if (existing.isEmpty()) {
            execution = approvals.gateNew(
                    principal,
                    OP_SIGNING_KEY_ROTATE,
                    "SIGNING_KEY",
                    null,
                    null,
                    false,
                    false,
                    null,
                    Map.of(),
                    reason,
                    "L3",
                    key);
        }
        Instant now = now();
        Rotation rotation = signingKeys.rotate(reason);
        SigningKeyRecord next = rotation.next();
        Recorded recorded = approvals.recordOutcome(
                OP_SIGNING_KEY_ROTATE,
                "SIGNING_KEY",
                next.keyId(),
                principal.operatorId(),
                reason,
                "L3",
                key,
                REF_SIGNING_KEY + next.keyId(),
                true,
                execution,
                now);
        Map<String, String> metadata = new LinkedHashMap<>(recorded.auditTrace());
        metadata.put("newKeyId", next.keyId());
        metadata.put("previousKeyId", rotation.previousKeyId() == null ? "" : rotation.previousKeyId());
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "SIGNING_KEY_ROTATED",
                "SIGNING_KEY",
                next.keyId(),
                metadata);
        return new SigningKeyRotationView(
                next.keyId(),
                next.algorithm(),
                next.publicKey(),
                next.status(),
                next.createdAt(),
                rotation.previousKeyId(),
                rotation.previousOverlapUntil());
    }

    private static String requireReason(String raw) {
        String reason = raw == null ? "" : raw.trim();
        if (reason.length() < 8 || reason.length() > 500) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "reason must contain 8 to 500 characters");
        }
        return reason;
    }

    private static String requireIdempotencyKey(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.IDEMPOTENCY_REQUIRED", "Idempotency-Key header is required");
        }
        String key = raw.trim();
        if (key.length() > 200) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Idempotency-Key is too long");
        }
        return key;
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    public record SigningKeyRotationView(
            String newKeyId,
            String algorithm,
            String publicKey,
            String status,
            Instant createdAt,
            String previousKeyId,
            Instant overlapUntil) {}
}
