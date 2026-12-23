package com.authority.cc.identity.application;

import com.authority.cc.identity.application.ApprovalService.ApprovalExecution;
import com.authority.cc.identity.application.ApprovalService.Recorded;
import com.authority.cc.identity.domain.ApprovalPolicy;
import com.authority.cc.identity.domain.Operator;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.identity.infrastructure.persistence.OperatorStore;
import com.authority.cc.identity.infrastructure.persistence.OperatorStore.ActiveSessionRow;
import com.authority.cc.identity.infrastructure.persistence.OperatorStore.OperatorSummary;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.operations.domain.Operation;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.crypto.MfaCrypto;
import com.authority.cc.shared.crypto.RecoveryCodes;
import com.authority.cc.shared.crypto.Totp;
import com.authority.cc.shared.error.ApiException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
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

/**
 * Révocation, réinitialisation, rôles et création d'opérateurs (R-21, CC-ADR-017 ; double contrôle
 * CC-ADR-021) — réservé au rôle ADMIN.
 */
@Service
public class OperatorAdminService {

    private static final String OP_OPERATOR_CREATE = ApprovalPolicy.OP_OPERATOR_CREATE;
    private static final String OP_OPERATOR_DISABLE = ApprovalPolicy.OP_OPERATOR_DISABLE;
    private static final String OP_OPERATOR_ENABLE = ApprovalPolicy.OP_OPERATOR_ENABLE;
    private static final String OP_OPERATOR_PASSWORD_RESET = ApprovalPolicy.OP_OPERATOR_PASSWORD_RESET;
    private static final String OP_OPERATOR_TOTP_RESET = ApprovalPolicy.OP_OPERATOR_TOTP_RESET;
    private static final String OP_OPERATOR_REVOKE_SESSIONS = ApprovalPolicy.OP_OPERATOR_REVOKE_SESSIONS;
    private static final String OP_OPERATOR_ROLES_CHANGE = ApprovalPolicy.OP_OPERATOR_ROLES_CHANGE;
    private static final String OP_OPERATOR_SESSION_REVOKE = "OPERATOR_SESSION_REVOKE";

    private static final String REF_OPERATOR = "operator:";
    private static final String REF_OPERATOR_SESSIONS = "operator-sessions:";
    private static final String REF_OPERATOR_SESSION = "operator-session:";
    private static final String ISSUER = "AUTHORITY Control Center";
    private static final Set<String> ALLOWED_ROLES = Set.of("OPERATOR", "ADMIN", "AUDITOR");
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    private final OperatorStore store;
    private final PasswordEncoder passwordEncoder;
    private final MfaCrypto mfaCrypto;
    private final StepUpService stepUp;
    private final OperationService operations;
    private final ApprovalService approvals;
    private final AuditService audit;

    public OperatorAdminService(
            OperatorStore store,
            PasswordEncoder passwordEncoder,
            MfaCrypto mfaCrypto,
            StepUpService stepUp,
            OperationService operations,
            ApprovalService approvals,
            AuditService audit) {
        this.store = store;
        this.passwordEncoder = passwordEncoder;
        this.mfaCrypto = mfaCrypto;
        this.stepUp = stepUp;
        this.operations = operations;
        this.approvals = approvals;
        this.audit = audit;
    }

    public List<OperatorAdminView> list(OperatorPrincipal principal) {
        OperatorGuard.requireAdmin(principal);
        return store.listSummaries(now()).stream().map(OperatorAdminService::toView).toList();
    }

    @Transactional(noRollbackFor = ApprovalPendingException.class)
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
        String email = rawEmail == null ? "" : rawEmail.trim().toLowerCase(Locale.ROOT);
        String displayName = rawDisplayName == null ? "" : rawDisplayName.trim();
        List<String> roles = normalizeRoles(rawRoles);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("email", email);
        params.put("displayName", displayName);
        params.put("roles", roles);
        boolean sensitive = ApprovalPolicy.actionSensitive(OP_OPERATOR_CREATE, false, roles);
        var existing = operations.findByIdempotencyKey(key);
        ApprovalExecution execution = null;
        if (existing.isPresent()) {
            var relaunch = approvals.relaunch(
                    principal, existing.get(), OP_OPERATOR_CREATE, null, params, rawReason, stepUpCode);
            if (relaunch.isReplay()) {
                return new OperatorCreatedView(requireView(replayIdFromOp(relaunch.replay(), REF_OPERATOR)), null, null, List.of());
            }
            execution = relaunch.execution();
        } else {
            stepUp.requireValid(principal.operatorId(), stepUpCode);
        }
        String reason = requireReason(rawReason);
        if (email.length() > 254 || !EMAIL.matcher(email).matches()) {
            throw invalid("Invalid email address");
        }
        if (displayName.isEmpty() || displayName.length() > 120) {
            throw invalid("displayName must contain 1 to 120 characters");
        }
        validatePassword(rawPassword);
        if (store.emailExists(email)) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Operator email already exists");
        }
        if (existing.isEmpty()) {
            execution = approvals.gateNew(
                    principal,
                    OP_OPERATOR_CREATE,
                    "OPERATOR",
                    null,
                    null,
                    false,
                    false,
                    roles,
                    params,
                    reason,
                    "L2",
                    key);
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
        Recorded recorded = approvals.recordOutcome(
                OP_OPERATOR_CREATE,
                "OPERATOR",
                id.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_OPERATOR + id,
                sensitive,
                execution,
                now);
        Map<String, String> metadata = new LinkedHashMap<>(recorded.auditTrace());
        metadata.put("email", email);
        metadata.put("roles", String.join(",", roles));
        metadata.put("mustChangePassword", "true");
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "OPERATOR_CREATED",
                "OPERATOR",
                id.toString(),
                metadata);
        return new OperatorCreatedView(
                requireView(id), totpSecret, Totp.otpauthUri(ISSUER, email, totpSecret), recoveryCodes);
    }

    @Transactional(noRollbackFor = ApprovalPendingException.class)
    public OperatorAdminView disable(
            OperatorPrincipal principal,
            UUID id,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireAdmin(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        var existing = operations.findByIdempotencyKey(key);
        ApprovalExecution execution = null;
        if (existing.isPresent()) {
            var relaunch = approvals.relaunch(
                    principal, existing.get(), OP_OPERATOR_DISABLE, id.toString(), Map.of(), rawReason, stepUpCode);
            if (relaunch.isReplay()) {
                return requireView(replayIdFromOp(relaunch.replay(), REF_OPERATOR));
            }
            execution = relaunch.execution();
        } else {
            stepUp.requireValid(principal.operatorId(), stepUpCode);
        }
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
        if (existing.isEmpty()) {
            execution = approvals.gateNew(
                    principal,
                    OP_OPERATOR_DISABLE,
                    "OPERATOR",
                    id.toString(),
                    id,
                    target.isAdmin(),
                    target.isAdmin() && !target.id().equals(principal.operatorId()),
                    null,
                    Map.of(),
                    reason,
                    "L2",
                    key);
        }
        Instant now = now();
        if (store.disable(id, reason, now) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Operator is already disabled");
        }
        int revoked = store.revokeAllSessions(id, now);
        Recorded recorded = approvals.recordOutcome(
                OP_OPERATOR_DISABLE,
                "OPERATOR",
                id.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_OPERATOR + id,
                ApprovalPolicy.actionSensitive(OP_OPERATOR_DISABLE, target.isAdmin(), null),
                execution,
                now);
        Map<String, String> metadata = new LinkedHashMap<>(recorded.auditTrace());
        metadata.put("email", target.email());
        metadata.put("revokedSessions", Integer.toString(revoked));
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "OPERATOR_DISABLED",
                "OPERATOR",
                id.toString(),
                metadata);
        return requireView(id);
    }

    @Transactional(noRollbackFor = ApprovalPendingException.class)
    public OperatorAdminView enable(
            OperatorPrincipal principal,
            UUID id,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireAdmin(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        var existing = operations.findByIdempotencyKey(key);
        ApprovalExecution execution = null;
        if (existing.isPresent()) {
            var relaunch = approvals.relaunch(
                    principal, existing.get(), OP_OPERATOR_ENABLE, id.toString(), Map.of(), rawReason, stepUpCode);
            if (relaunch.isReplay()) {
                return requireView(replayIdFromOp(relaunch.replay(), REF_OPERATOR));
            }
            execution = relaunch.execution();
        } else {
            stepUp.requireValid(principal.operatorId(), stepUpCode);
        }
        String reason = requireReason(rawReason);
        Operator target = requireOperator(id);
        if (target.isActive()) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Operator is already active");
        }
        if (existing.isEmpty()) {
            execution = approvals.gateNew(
                    principal,
                    OP_OPERATOR_ENABLE,
                    "OPERATOR",
                    id.toString(),
                    id,
                    target.isAdmin(),
                    false,
                    null,
                    Map.of(),
                    reason,
                    "L2",
                    key);
        }
        Instant now = now();
        if (store.enable(id, now) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Operator is already active");
        }
        Recorded recorded = approvals.recordOutcome(
                OP_OPERATOR_ENABLE,
                "OPERATOR",
                id.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_OPERATOR + id,
                ApprovalPolicy.actionSensitive(OP_OPERATOR_ENABLE, target.isAdmin(), null),
                execution,
                now);
        Map<String, String> metadata = new LinkedHashMap<>(recorded.auditTrace());
        metadata.put("email", target.email());
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "OPERATOR_ENABLED",
                "OPERATOR",
                id.toString(),
                metadata);
        return requireView(id);
    }

    @Transactional(noRollbackFor = ApprovalPendingException.class)
    public OperatorAdminView resetPassword(
            OperatorPrincipal principal,
            UUID id,
            String rawNewPassword,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireAdmin(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        var existing = operations.findByIdempotencyKey(key);
        ApprovalExecution execution = null;
        if (existing.isPresent()) {
            var relaunch = approvals.relaunch(
                    principal,
                    existing.get(),
                    OP_OPERATOR_PASSWORD_RESET,
                    id.toString(),
                    Map.of(),
                    rawReason,
                    stepUpCode);
            if (relaunch.isReplay()) {
                return requireView(replayIdFromOp(relaunch.replay(), REF_OPERATOR));
            }
            execution = relaunch.execution();
        } else {
            stepUp.requireValid(principal.operatorId(), stepUpCode);
        }
        String reason = requireReason(rawReason);
        Operator target = requireOperator(id);
        validatePassword(rawNewPassword);
        if (existing.isEmpty()) {
            execution = approvals.gateNew(
                    principal,
                    OP_OPERATOR_PASSWORD_RESET,
                    "OPERATOR",
                    id.toString(),
                    id,
                    target.isAdmin(),
                    target.isActive() && target.isAdmin() && !target.id().equals(principal.operatorId()),
                    null,
                    Map.of(),
                    reason,
                    "L2",
                    key);
        }
        Instant now = now();
        if (store.updatePassword(id, passwordEncoder.encode(rawNewPassword), true, now) != 1) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Operator not found");
        }
        int revoked = store.revokeAllSessions(id, now);
        Recorded recorded = approvals.recordOutcome(
                OP_OPERATOR_PASSWORD_RESET,
                "OPERATOR",
                id.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_OPERATOR + id,
                ApprovalPolicy.actionSensitive(OP_OPERATOR_PASSWORD_RESET, target.isAdmin(), null),
                execution,
                now);
        Map<String, String> metadata = new LinkedHashMap<>(recorded.auditTrace());
        metadata.put("email", target.email());
        metadata.put("revokedSessions", Integer.toString(revoked));
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "OPERATOR_PASSWORD_RESET",
                "OPERATOR",
                id.toString(),
                metadata);
        return requireView(id);
    }

    @Transactional(noRollbackFor = ApprovalPendingException.class)
    public TotpResetView resetTotp(
            OperatorPrincipal principal,
            UUID id,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireAdmin(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        var existing = operations.findByIdempotencyKey(key);
        ApprovalExecution execution = null;
        if (existing.isPresent()) {
            var relaunch = approvals.relaunch(
                    principal, existing.get(), OP_OPERATOR_TOTP_RESET, id.toString(), Map.of(), rawReason, stepUpCode);
            if (relaunch.isReplay()) {
                return new TotpResetView(requireView(replayIdFromOp(relaunch.replay(), REF_OPERATOR)), null, null, List.of());
            }
            execution = relaunch.execution();
        } else {
            stepUp.requireValid(principal.operatorId(), stepUpCode);
        }
        String reason = requireReason(rawReason);
        Operator target = requireOperator(id);
        if (existing.isEmpty()) {
            execution = approvals.gateNew(
                    principal,
                    OP_OPERATOR_TOTP_RESET,
                    "OPERATOR",
                    id.toString(),
                    id,
                    target.isAdmin(),
                    target.isActive() && target.isAdmin() && !target.id().equals(principal.operatorId()),
                    null,
                    Map.of(),
                    reason,
                    "L2",
                    key);
        }
        Instant now = now();
        String totpSecret = Totp.generateSecret();
        if (store.updateTotpSecret(id, mfaCrypto.encrypt(totpSecret), now) != 1) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Operator not found");
        }
        int invalidated = store.consumeAllUnusedRecoveryCodes(id, now);
        List<String> recoveryCodes = issueRecoveryCodes(id, now);
        int revoked = store.revokeAllSessions(id, now);
        Recorded recorded = approvals.recordOutcome(
                OP_OPERATOR_TOTP_RESET,
                "OPERATOR",
                id.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_OPERATOR + id,
                ApprovalPolicy.actionSensitive(OP_OPERATOR_TOTP_RESET, target.isAdmin(), null),
                execution,
                now);
        Map<String, String> metadata = new LinkedHashMap<>(recorded.auditTrace());
        metadata.put("email", target.email());
        metadata.put("revokedSessions", Integer.toString(revoked));
        metadata.put("invalidatedRecoveryCodes", Integer.toString(invalidated));
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "OPERATOR_TOTP_RESET",
                "OPERATOR",
                id.toString(),
                metadata);
        return new TotpResetView(
                requireView(id), totpSecret, Totp.otpauthUri(ISSUER, target.email(), totpSecret), recoveryCodes);
    }

    @Transactional(noRollbackFor = ApprovalPendingException.class)
    public SessionsRevokedView revokeSessions(
            OperatorPrincipal principal,
            UUID id,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireAdmin(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        var existing = operations.findByIdempotencyKey(key);
        ApprovalExecution execution = null;
        if (existing.isPresent()) {
            var relaunch = approvals.relaunch(
                    principal,
                    existing.get(),
                    OP_OPERATOR_REVOKE_SESSIONS,
                    id.toString(),
                    Map.of(),
                    rawReason,
                    stepUpCode);
            if (relaunch.isReplay()) {
                return parseSessionsReplay(relaunch.replay().resultReference(), id);
            }
            execution = relaunch.execution();
        } else {
            stepUp.requireValid(principal.operatorId(), stepUpCode);
        }
        String reason = requireReason(rawReason);
        Operator target = requireOperator(id);
        if (existing.isEmpty()) {
            execution = approvals.gateNew(
                    principal,
                    OP_OPERATOR_REVOKE_SESSIONS,
                    "OPERATOR",
                    id.toString(),
                    id,
                    target.isAdmin(),
                    target.isActive() && target.isAdmin() && !target.id().equals(principal.operatorId()),
                    null,
                    Map.of(),
                    reason,
                    "L2",
                    key);
        }
        Instant now = now();
        int revoked = store.revokeAllSessions(id, now);
        String reference = REF_OPERATOR_SESSIONS + id + ":" + revoked;
        Recorded recorded = approvals.recordOutcome(
                OP_OPERATOR_REVOKE_SESSIONS,
                "OPERATOR",
                id.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                reference,
                ApprovalPolicy.actionSensitive(OP_OPERATOR_REVOKE_SESSIONS, target.isAdmin(), null),
                execution,
                now);
        Map<String, String> metadata = new LinkedHashMap<>(recorded.auditTrace());
        metadata.put("email", target.email());
        metadata.put("revokedSessions", Integer.toString(revoked));
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "OPERATOR_SESSIONS_REVOKED",
                "OPERATOR",
                id.toString(),
                metadata);
        return new SessionsRevokedView(id, revoked);
    }

    @Transactional(noRollbackFor = ApprovalPendingException.class)
    public OperatorAdminView changeRoles(
            OperatorPrincipal principal,
            UUID id,
            List<String> rawRoles,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireAdmin(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        List<String> roles = normalizeRoles(rawRoles);
        Map<String, Object> params = Map.of("roles", roles);
        var existing = operations.findByIdempotencyKey(key);
        ApprovalExecution execution = null;
        if (existing.isPresent()) {
            var relaunch = approvals.relaunch(
                    principal, existing.get(), OP_OPERATOR_ROLES_CHANGE, id.toString(), params, rawReason, stepUpCode);
            if (relaunch.isReplay()) {
                return requireView(replayIdFromOp(relaunch.replay(), REF_OPERATOR));
            }
            execution = relaunch.execution();
        } else {
            stepUp.requireValid(principal.operatorId(), stepUpCode);
        }
        String reason = requireReason(rawReason);
        Operator target = requireOperator(id);
        if (target.id().equals(principal.operatorId())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Cannot change your own roles");
        }
        List<String> currentRoles = normalizeRoles(target.roles());
        if (currentRoles.equals(roles)) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Roles are unchanged");
        }
        if (ApprovalPolicy.removalLeavesNoActiveAdmin(
                target.isActive() && target.isAdmin(),
                roles.contains("ADMIN"),
                store.countActiveAdmins())) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Cannot remove ADMIN from the last active administrator");
        }
        boolean sensitive = ApprovalPolicy.actionSensitive(OP_OPERATOR_ROLES_CHANGE, target.isAdmin(), roles);
        if (existing.isEmpty()) {
            execution = approvals.gateNew(
                    principal,
                    OP_OPERATOR_ROLES_CHANGE,
                    "OPERATOR",
                    id.toString(),
                    id,
                    target.isAdmin(),
                    target.isActive() && target.isAdmin() && !target.id().equals(principal.operatorId()),
                    roles,
                    params,
                    reason,
                    sensitive ? "L3" : "L1",
                    key);
        }
        Instant now = now();
        if (store.updateRoles(id, roles, now) != 1) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Operator not found");
        }
        Recorded recorded = approvals.recordOutcome(
                OP_OPERATOR_ROLES_CHANGE,
                "OPERATOR",
                id.toString(),
                principal.operatorId(),
                reason,
                sensitive ? "L3" : "L1",
                key,
                REF_OPERATOR + id,
                sensitive,
                execution,
                now);
        Map<String, String> metadata = new LinkedHashMap<>(recorded.auditTrace());
        metadata.put("email", target.email());
        metadata.put("rolesBefore", String.join(",", currentRoles));
        metadata.put("rolesAfter", String.join(",", roles));
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "OPERATOR_ROLES_CHANGED",
                "OPERATOR",
                id.toString(),
                metadata);
        return requireView(id);
    }

    public List<OperatorSessionView> listSessions(OperatorPrincipal principal, UUID id) {
        OperatorGuard.requireAdmin(principal);
        requireOperator(id);
        Instant now = now();
        return store.listActiveSessions(id, now).stream()
                .map(row -> toSessionView(row, principal.sessionId()))
                .toList();
    }

    @Transactional
    public SessionRevokedView revokeSession(
            OperatorPrincipal principal,
            UUID id,
            UUID sessionId,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireAdmin(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        var existing = operations.findByIdempotencyKey(key);
        if (existing.isPresent()) {
            if (!OP_OPERATOR_SESSION_REVOKE.equals(existing.get().operationType())) {
                throw new ApiException(
                        HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotency key already used for another operation");
            }
            String expected = REF_OPERATOR_SESSION + id + ":" + sessionId;
            if (!expected.equals(existing.get().resultReference())) {
                throw new ApiException(
                        HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotency key already used for another operation");
            }
            return new SessionRevokedView(id, sessionId);
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        Operator target = requireOperator(id);
        Instant now = now();
        if (store.revokeSessionOfOperator(id, sessionId, now) != 1) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Active session not found");
        }
        var operation = operations.record(
                OP_OPERATOR_SESSION_REVOKE,
                "OPERATOR",
                id.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_OPERATOR_SESSION + id + ":" + sessionId);
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("operationId", operation.id().toString());
        metadata.put("email", target.email());
        metadata.put("sessionId", sessionId.toString());
        metadata.put("approvalMode", ApprovalPolicy.SINGLE_OPERATOR);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "OPERATOR_SESSION_REVOKED",
                "OPERATOR",
                id.toString(),
                metadata);
        return new SessionRevokedView(id, sessionId);
    }

    private static OperatorSessionView toSessionView(ActiveSessionRow row, UUID currentSessionId) {
        return new OperatorSessionView(
                row.sessionId(),
                row.createdAt(),
                row.expiresAt(),
                row.ipAddress(),
                row.userAgent(),
                row.sessionId().equals(currentSessionId));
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

    private static UUID replayIdFromOp(Operation operation, String refPrefix) {
        String reference = operation.resultReference();
        if (reference == null || !reference.startsWith(refPrefix)) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotent operation result is unavailable");
        }
        try {
            return UUID.fromString(reference.substring(refPrefix.length()));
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

    public record OperatorSessionView(
            UUID sessionId,
            Instant createdAt,
            Instant expiresAt,
            String ipAddress,
            String userAgent,
            boolean current) {}

    public record SessionRevokedView(UUID operatorId, UUID sessionId) {}
}
