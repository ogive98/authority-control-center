package com.authority.cc.identity.application;

import com.authority.cc.identity.domain.Operator;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.identity.infrastructure.persistence.OperatorStore;
import com.authority.cc.identity.infrastructure.persistence.OperatorStore.OperatorSummary;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.crypto.MfaCrypto;
import com.authority.cc.shared.crypto.RecoveryCodes;
import com.authority.cc.shared.crypto.Totp;
import com.authority.cc.shared.error.ApiException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Révocation, réinitialisation et création d'opérateurs (R-21, CC-ADR-017) — réservé au rôle ADMIN. */
@Service
public class OperatorAdminService {

    private static final String OP_OPERATOR_CREATE = "OPERATOR_CREATE";
    private static final String OP_OPERATOR_DISABLE = "OPERATOR_DISABLE";
    private static final String OP_OPERATOR_ENABLE = "OPERATOR_ENABLE";
    private static final String OP_OPERATOR_PASSWORD_RESET = "OPERATOR_PASSWORD_RESET";
    private static final String OP_OPERATOR_TOTP_RESET = "OPERATOR_TOTP_RESET";
    private static final String OP_OPERATOR_REVOKE_SESSIONS = "OPERATOR_REVOKE_SESSIONS";

    private static final String REF_OPERATOR = "operator:";
    private static final String REF_OPERATOR_SESSIONS = "operator-sessions:";
    private static final String ISSUER = "AUTHORITY Control Center";
    private static final Set<String> ALLOWED_ROLES = Set.of("OPERATOR", "ADMIN", "AUDITOR");
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    private final OperatorStore store;
    private final PasswordEncoder passwordEncoder;
    private final MfaCrypto mfaCrypto;
    private final StepUpService stepUp;
    private final OperationService operations;
    private final AuditService audit;

    public OperatorAdminService(
            OperatorStore store,
            PasswordEncoder passwordEncoder,
            MfaCrypto mfaCrypto,
            StepUpService stepUp,
            OperationService operations,
            AuditService audit) {
        this.store = store;
        this.passwordEncoder = passwordEncoder;
        this.mfaCrypto = mfaCrypto;
        this.stepUp = stepUp;
        this.operations = operations;
        this.audit = audit;
    }

    public List<OperatorAdminView> list(OperatorPrincipal principal) {
        OperatorGuard.requireAdmin(principal);
        return store.listSummaries(now()).stream().map(OperatorAdminService::toView).toList();
    }

    @Transactional
    public OperatorCreatedView create(
            OperatorPrincipal principal,
            String rawEmail,
            String rawDisplayName,
            List<String> rawRoles,
            String rawPassword,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireAdmin(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_OPERATOR_CREATE, REF_OPERATOR);
        if (replay.isPresent()) {
            return new OperatorCreatedView(requireView(replay.get()), null, null, List.of());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        String email = rawEmail == null ? "" : rawEmail.trim().toLowerCase(Locale.ROOT);
        if (email.length() > 254 || !EMAIL.matcher(email).matches()) {
            throw invalid("Invalid email address");
        }
        String displayName = rawDisplayName == null ? "" : rawDisplayName.trim();
        if (displayName.isEmpty() || displayName.length() > 120) {
            throw invalid("displayName must contain 1 to 120 characters");
        }
        List<String> roles = normalizeRoles(rawRoles);
        validatePassword(rawPassword);
        if (store.emailExists(email)) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Operator email already exists");
        }
        Instant now = now();
        UUID id = UUID.randomUUID();
        String totpSecret = Totp.generateSecret();
        Operator operator = new Operator(
                id,
                email,
                displayName,
                passwordEncoder.encode(rawPassword),
                mfaCrypto.encrypt(totpSecret),
                roles,
                Operator.STATUS_ACTIVE,
                now,
                null,
                null,
                true,
                null);
        store.insert(operator);
        List<String> recoveryCodes = issueRecoveryCodes(id, now);
        var operation = operations.record(
                OP_OPERATOR_CREATE,
                "OPERATOR",
                id.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_OPERATOR + id);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "OPERATOR_CREATED",
                "OPERATOR",
                id.toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "email", email,
                        "roles", String.join(",", roles),
                        "mustChangePassword", "true"));
        return new OperatorCreatedView(
                requireView(id), totpSecret, Totp.otpauthUri(ISSUER, email, totpSecret), recoveryCodes);
    }

    @Transactional
    public OperatorAdminView disable(
            OperatorPrincipal principal,
            UUID id,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireAdmin(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_OPERATOR_DISABLE, REF_OPERATOR);
        if (replay.isPresent()) {
            return requireView(replay.get());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        Operator target = requireOperator(id);
        if (target.id().equals(principal.operatorId())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Cannot disable your own account");
        }
        if (!target.isActive()) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Operator is already disabled");
        }
        if (target.isAdmin() && store.countActiveAdmins() <= 1) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Cannot disable the last active administrator");
        }
        Instant now = now();
        if (store.disable(id, reason, now) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Operator is already disabled");
        }
        int revoked = store.revokeAllSessions(id, now);
        var operation = operations.record(
                OP_OPERATOR_DISABLE,
                "OPERATOR",
                id.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_OPERATOR + id);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "OPERATOR_DISABLED",
                "OPERATOR",
                id.toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "email", target.email(),
                        "revokedSessions", Integer.toString(revoked)));
        return requireView(id);
    }

    @Transactional
    public OperatorAdminView enable(
            OperatorPrincipal principal,
            UUID id,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireAdmin(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_OPERATOR_ENABLE, REF_OPERATOR);
        if (replay.isPresent()) {
            return requireView(replay.get());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        Operator target = requireOperator(id);
        if (target.isActive()) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Operator is already active");
        }
        Instant now = now();
        if (store.enable(id, now) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Operator is already active");
        }
        var operation = operations.record(
                OP_OPERATOR_ENABLE,
                "OPERATOR",
                id.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_OPERATOR + id);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "OPERATOR_ENABLED",
                "OPERATOR",
                id.toString(),
                Map.of("operationId", operation.id().toString(), "email", target.email()));
        return requireView(id);
    }

    @Transactional
    public OperatorAdminView resetPassword(
            OperatorPrincipal principal,
            UUID id,
            String rawNewPassword,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireAdmin(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_OPERATOR_PASSWORD_RESET, REF_OPERATOR);
        if (replay.isPresent()) {
            return requireView(replay.get());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        Operator target = requireOperator(id);
        validatePassword(rawNewPassword);
        Instant now = now();
        if (store.updatePassword(id, passwordEncoder.encode(rawNewPassword), true, now) != 1) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Operator not found");
        }
        int revoked = store.revokeAllSessions(id, now);
        var operation = operations.record(
                OP_OPERATOR_PASSWORD_RESET,
                "OPERATOR",
                id.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_OPERATOR + id);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "OPERATOR_PASSWORD_RESET",
                "OPERATOR",
                id.toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "email", target.email(),
                        "revokedSessions", Integer.toString(revoked)));
        return requireView(id);
    }

    @Transactional
    public TotpResetView resetTotp(
            OperatorPrincipal principal,
            UUID id,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireAdmin(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_OPERATOR_TOTP_RESET, REF_OPERATOR);
        if (replay.isPresent()) {
            return new TotpResetView(requireView(replay.get()), null, null, List.of());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        Operator target = requireOperator(id);
        Instant now = now();
        String totpSecret = Totp.generateSecret();
        if (store.updateTotpSecret(id, mfaCrypto.encrypt(totpSecret), now) != 1) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Operator not found");
        }
        int invalidated = store.consumeAllUnusedRecoveryCodes(id, now);
        List<String> recoveryCodes = issueRecoveryCodes(id, now);
        int revoked = store.revokeAllSessions(id, now);
        var operation = operations.record(
                OP_OPERATOR_TOTP_RESET,
                "OPERATOR",
                id.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_OPERATOR + id);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "OPERATOR_TOTP_RESET",
                "OPERATOR",
                id.toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "email", target.email(),
                        "revokedSessions", Integer.toString(revoked),
                        "invalidatedRecoveryCodes", Integer.toString(invalidated)));
        return new TotpResetView(
                requireView(id), totpSecret, Totp.otpauthUri(ISSUER, target.email(), totpSecret), recoveryCodes);
    }

    @Transactional
    public SessionsRevokedView revokeSessions(
            OperatorPrincipal principal,
            UUID id,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireAdmin(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        var existing = operations.findByIdempotencyKey(key);
        if (existing.isPresent()) {
            if (!OP_OPERATOR_REVOKE_SESSIONS.equals(existing.get().operationType())) {
                throw new ApiException(
                        HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotency key already used for another operation");
            }
            return parseSessionsReplay(existing.get().resultReference(), id);
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        Operator target = requireOperator(id);
        Instant now = now();
        int revoked = store.revokeAllSessions(id, now);
        var operation = operations.record(
                OP_OPERATOR_REVOKE_SESSIONS,
                "OPERATOR",
                id.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_OPERATOR_SESSIONS + id + ":" + revoked);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "OPERATOR_SESSIONS_REVOKED",
                "OPERATOR",
                id.toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "email", target.email(),
                        "revokedSessions", Integer.toString(revoked)));
        return new SessionsRevokedView(id, revoked);
    }

    private SessionsRevokedView parseSessionsReplay(String reference, UUID requestedId) {
        if (reference == null || !reference.startsWith(REF_OPERATOR_SESSIONS)) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotent operation result is unavailable");
        }
        String payload = reference.substring(REF_OPERATOR_SESSIONS.length());
        int sep = payload.lastIndexOf(':');
        if (sep <= 0 || sep == payload.length() - 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotent operation result is unavailable");
        }
        try {
            UUID targetId = UUID.fromString(payload.substring(0, sep));
            int revoked = Integer.parseInt(payload.substring(sep + 1));
            if (!targetId.equals(requestedId)) {
                throw new ApiException(
                        HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotency key already used for another operation");
            }
            return new SessionsRevokedView(targetId, revoked);
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotent operation result is unavailable");
        }
    }

    private List<String> issueRecoveryCodes(UUID operatorId, Instant now) {
        List<String> codes = RecoveryCodes.generateBatch();
        UUID batchId = UUID.randomUUID();
        for (int i = 0; i < codes.size(); i++) {
            store.insertRecoveryCode(
                    UUID.randomUUID(),
                    operatorId,
                    batchId,
                    i,
                    passwordEncoder.encode(RecoveryCodes.normalize(codes.get(i))),
                    now);
        }
        return codes;
    }

    private static List<String> normalizeRoles(List<String> rawRoles) {
        if (rawRoles == null || rawRoles.isEmpty()) {
            throw invalid("At least one role is required");
        }
        TreeSet<String> roles = new TreeSet<>();
        for (String raw : rawRoles) {
            String role = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
            if (!ALLOWED_ROLES.contains(role)) {
                throw invalid("Role must be one of OPERATOR, ADMIN, AUDITOR");
            }
            roles.add(role);
        }
        return List.copyOf(roles);
    }

    private static void validatePassword(String password) {
        if (password == null || password.length() < 12 || password.length() > 200) {
            throw invalid("Password must contain 12 to 200 characters");
        }
    }

    private Operator requireOperator(UUID id) {
        return store.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Operator not found"));
    }

    private OperatorAdminView requireView(UUID id) {
        return store.listSummaries(now()).stream()
                .filter(row -> row.id().equals(id))
                .findFirst()
                .map(OperatorAdminService::toView)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Operator not found"));
    }

    private static OperatorAdminView toView(OperatorSummary row) {
        List<String> roles = row.roles().stream().map(role -> role.trim().toUpperCase(Locale.ROOT)).sorted().toList();
        return new OperatorAdminView(
                row.id(),
                row.email(),
                row.displayName(),
                roles,
                row.status(),
                row.mustChangePassword(),
                row.createdAt(),
                row.passwordChangedAt(),
                row.disabledAt(),
                row.disabledReason(),
                row.activeSessions());
    }

    private static String requireReason(String raw) {
        String reason = raw == null ? "" : raw.trim();
        if (reason.length() < 8 || reason.length() > 500) {
            throw invalid("reason must contain 8 to 500 characters");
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
            throw invalid("Idempotency-Key is too long");
        }
        return key;
    }

    private Optional<UUID> replayId(String key, String expectedType, String refPrefix) {
        var existing = operations.findByIdempotencyKey(key);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        if (!expectedType.equals(existing.get().operationType())) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotency key already used for another operation");
        }
        String reference = existing.get().resultReference();
        if (reference == null || !reference.startsWith(refPrefix)) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotent operation result is unavailable");
        }
        try {
            return Optional.of(UUID.fromString(reference.substring(refPrefix.length())));
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotent operation result is unavailable");
        }
    }

    private static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", detail);
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    public record OperatorAdminView(
            UUID id,
            String email,
            String displayName,
            List<String> roles,
            String status,
            boolean mustChangePassword,
            Instant createdAt,
            Instant passwordChangedAt,
            Instant disabledAt,
            String disabledReason,
            long activeSessions) {}

    public record OperatorCreatedView(
            OperatorAdminView operator, String totpSecret, String totpUri, List<String> recoveryCodes) {}

    public record TotpResetView(
            OperatorAdminView operator, String totpSecret, String totpUri, List<String> recoveryCodes) {}

    public record SessionsRevokedView(UUID operatorId, int revokedSessions) {}
}
