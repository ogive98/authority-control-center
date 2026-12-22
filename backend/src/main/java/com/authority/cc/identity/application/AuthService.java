package com.authority.cc.identity.application;

import com.authority.cc.identity.application.SessionService.AuthenticatedSession;
import com.authority.cc.identity.application.SessionService.IssuedSession;
import com.authority.cc.identity.domain.Operator;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.identity.infrastructure.persistence.OperatorStore;
import com.authority.cc.identity.infrastructure.persistence.OperatorStore.RecoveryCodeRecord;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.crypto.ChallengeTokenService;
import com.authority.cc.shared.crypto.ChallengeTokenService.InvalidChallengeException;
import com.authority.cc.shared.crypto.MfaCrypto;
import com.authority.cc.shared.crypto.RecoveryCodes;
import com.authority.cc.shared.crypto.Totp;
import com.authority.cc.shared.error.ApiException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {

    private static final int MAX_FAILURES = 5;
    private static final Duration FAILURE_WINDOW = Duration.ofMinutes(15);
    private static final String KIND_PASSWORD = "PASSWORD";
    private static final String KIND_MFA = "MFA";
    private static final String KIND_RECOVERY = "RECOVERY";
    private static final int TOTP_WINDOW = 1;

    private final OperatorStore store;
    private final SessionService sessions;
    private final MfaCrypto mfaCrypto;
    private final ChallengeTokenService challengeTokens;
    private final PasswordEncoder passwordEncoder;
    private final AuditService audit;
    private final String dummyHash;

    public AuthService(
            OperatorStore store,
            SessionService sessions,
            MfaCrypto mfaCrypto,
            ChallengeTokenService challengeTokens,
            PasswordEncoder passwordEncoder,
            AuditService audit) {
        this.store = store;
        this.sessions = sessions;
        this.mfaCrypto = mfaCrypto;
        this.challengeTokens = challengeTokens;
        this.passwordEncoder = passwordEncoder;
        this.audit = audit;
        this.dummyHash = passwordEncoder.encode("cc-dummy-password-placeholder");
    }

    @Transactional(noRollbackFor = ApiException.class)
    public LoginResult login(String rawEmail, String password, String ipAddress, String userAgent) {
        String email = normalizeEmail(rawEmail);
        Instant now = Instant.now();
        enforceThrottle(KIND_PASSWORD, email, null, now, "PASSWORD");

        Optional<Operator> found = store.findByEmail(email);
        boolean passwordOk = found.isPresent()
                && password != null
                && password.length() <= 200
                && passwordEncoder.matches(password, found.get().passwordHash());
        if (found.isEmpty()) {
            passwordEncoder.matches(password == null ? "" : password, dummyHash);
        }
        if (!passwordOk) {
            UUID operatorId = found.map(Operator::id).orElse(null);
            store.recordAttempt(operatorId, email, KIND_PASSWORD, false, ipAddress, now);
            audit.append(
                    "OPERATOR",
                    operatorId == null ? null : operatorId.toString(),
                    "OPERATOR_LOGIN_FAILED",
                    "OPERATOR",
                    operatorId == null ? null : operatorId.toString(),
                    Map.of("reason", "INVALID_CREDENTIALS", "email", email));
            throw new ApiException(HttpStatus.UNAUTHORIZED, "CC.INVALID_CREDENTIALS", "Invalid email or password");
        }
        Operator operator = found.get();
        if (!operator.isActive()) {
            store.recordAttempt(operator.id(), email, KIND_PASSWORD, false, ipAddress, now);
            audit.append(
                    "OPERATOR",
                    operator.id().toString(),
                    "OPERATOR_LOGIN_FAILED",
                    "OPERATOR",
                    operator.id().toString(),
                    Map.of("reason", "OPERATOR_DISABLED"));
            throw new ApiException(HttpStatus.FORBIDDEN, "CC.OPERATOR_DISABLED", "Operator account is disabled");
        }
        store.recordAttempt(operator.id(), email, KIND_PASSWORD, true, ipAddress, now);
        audit.append(
                "OPERATOR",
                operator.id().toString(),
                "OPERATOR_PASSWORD_FACTOR_OK",
                "OPERATOR",
                operator.id().toString(),
                Map.of());
        String mfaToken = challengeTokens.issue(operator.id());
        return new LoginResult(true, mfaToken, challengeTokens.ttlSeconds());
    }

    @Transactional(noRollbackFor = ApiException.class)
    public IssuedSession verifyMfa(String mfaToken, String code, String ipAddress, String userAgent) {
        UUID operatorId;
        try {
            operatorId = challengeTokens.verify(mfaToken);
        } catch (InvalidChallengeException e) {
            audit.append(
                    "ANONYMOUS",
                    null,
                    "OPERATOR_MFA_FAILED",
                    "OPERATOR",
                    null,
                    Map.of("reason", "CHALLENGE_INVALID"));
            throw new ApiException(
                    HttpStatus.UNAUTHORIZED, "CC.MFA_CHALLENGE_INVALID", "Invalid or expired MFA challenge");
        }
        Operator operator = store.findById(operatorId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.UNAUTHORIZED, "CC.MFA_CHALLENGE_INVALID", "Invalid or expired MFA challenge"));
        if (!operator.isActive()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CC.OPERATOR_DISABLED", "Operator account is disabled");
        }
        Instant now = Instant.now();
        enforceThrottle(KIND_MFA, operator.email(), operator.id(), now, "MFA");

        String totpSecret = mfaCrypto.decrypt(operator.totpSecretEnc());
        if (!Totp.verify(totpSecret, code, now, TOTP_WINDOW)) {
            store.recordAttempt(operator.id(), operator.email(), KIND_MFA, false, ipAddress, now);
            audit.append(
                    "OPERATOR",
                    operator.id().toString(),
                    "OPERATOR_MFA_FAILED",
                    "OPERATOR",
                    operator.id().toString(),
                    Map.of("reason", "INVALID_CODE"));
            throw new ApiException(HttpStatus.UNAUTHORIZED, "CC.MFA_CODE_INVALID", "Invalid authentication code");
        }
        store.recordAttempt(operator.id(), operator.email(), KIND_MFA, true, ipAddress, now);
        IssuedSession issued = sessions.create(operator, ipAddress, userAgent);
        audit.append(
                "OPERATOR",
                operator.id().toString(),
                "OPERATOR_LOGIN_SUCCEEDED",
                "OPERATOR",
                operator.id().toString(),
                Map.of("sessionId", issued.principal().sessionId().toString()));
        return issued;
    }

    @Transactional(noRollbackFor = ApiException.class)
    public RecoveryResult recovery(String rawEmail, String recoveryCode, String ipAddress, String userAgent) {
        String email = normalizeEmail(rawEmail);
        Instant now = Instant.now();
        enforceThrottle(KIND_RECOVERY, email, null, now, "RECOVERY");

        Optional<Operator> found = store.findByEmail(email);
        String normalized = RecoveryCodes.normalize(recoveryCode);
        if (found.isEmpty() || !RecoveryCodes.isWellFormed(normalized)) {
            passwordEncoder.matches(normalized.isEmpty() ? "x" : normalized, dummyHash);
            store.recordAttempt(found.map(Operator::id).orElse(null), email, KIND_RECOVERY, false, ipAddress, now);
            audit.append(
                    "ANONYMOUS",
                    found.map(o -> o.id().toString()).orElse(null),
                    "OPERATOR_RECOVERY_FAILED",
                    "OPERATOR",
                    found.map(o -> o.id().toString()).orElse(null),
                    Map.of("reason", "INVALID_CODE", "email", email));
            throw new ApiException(HttpStatus.UNAUTHORIZED, "CC.RECOVERY_CODE_INVALID", "Invalid recovery code");
        }
        Operator operator = found.get();
        if (!operator.isActive()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CC.OPERATOR_DISABLED", "Operator account is disabled");
        }
        List<RecoveryCodeRecord> unused = store.findUnusedRecoveryCodes(operator.id());
        RecoveryCodeRecord matched = null;
        for (RecoveryCodeRecord candidate : unused) {
            if (passwordEncoder.matches(normalized, candidate.codeHash())) {
                matched = candidate;
                break;
            }
        }
        if (matched == null) {
            store.recordAttempt(operator.id(), email, KIND_RECOVERY, false, ipAddress, now);
            audit.append(
                    "OPERATOR",
                    operator.id().toString(),
                    "OPERATOR_RECOVERY_FAILED",
                    "OPERATOR",
                    operator.id().toString(),
                    Map.of("reason", "INVALID_CODE"));
            throw new ApiException(HttpStatus.UNAUTHORIZED, "CC.RECOVERY_CODE_INVALID", "Invalid recovery code");
        }

        store.consumeRecoveryBatch(operator.id(), matched.batchId(), now);
        List<String> newCodes = RecoveryCodes.generateBatch();
        UUID newBatchId = UUID.randomUUID();
        for (int i = 0; i < newCodes.size(); i++) {
            store.insertRecoveryCode(
                    UUID.randomUUID(),
                    operator.id(),
                    newBatchId,
                    i,
                    passwordEncoder.encode(RecoveryCodes.normalize(newCodes.get(i))),
                    now);
        }
        store.recordAttempt(operator.id(), email, KIND_RECOVERY, true, ipAddress, now);
        IssuedSession issued = sessions.create(operator, ipAddress, userAgent);
        audit.append(
                "OPERATOR",
                operator.id().toString(),
                "OPERATOR_RECOVERY_USED",
                "OPERATOR",
                operator.id().toString(),
                Map.of("sessionId", issued.principal().sessionId().toString()));
        return new RecoveryResult(issued, newCodes);
    }

    /** Changement de mot de passe par l'opérateur lui-même ; révoque ses autres sessions actives. */
    @Transactional(noRollbackFor = ApiException.class)
    public int changePassword(OperatorPrincipal principal, String currentPassword, String newPassword) {
        Operator operator = store.findById(principal.operatorId())
                .orElseThrow(() -> new ApiException(
                        HttpStatus.UNAUTHORIZED, "CC.SESSION_REQUIRED", "Authentication required"));
        String current = currentPassword == null ? "" : currentPassword;
        boolean currentOk = current.length() <= 200 && passwordEncoder.matches(current, operator.passwordHash());
        if (!currentOk) {
            passwordEncoder.matches(current.isEmpty() ? "x" : current, dummyHash);
            audit.append(
                    "OPERATOR",
                    operator.id().toString(),
                    "OPERATOR_PASSWORD_CHANGE_FAILED",
                    "OPERATOR",
                    operator.id().toString(),
                    Map.of("reason", "INVALID_CURRENT_PASSWORD"));
            throw new ApiException(HttpStatus.UNAUTHORIZED, "CC.INVALID_CREDENTIALS", "Current password is invalid");
        }
        if (newPassword == null || newPassword.length() < 12 || newPassword.length() > 200) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "CC.VALIDATION_FAILED",
                    "New password must contain 12 to 200 characters");
        }
        if (passwordEncoder.matches(newPassword, operator.passwordHash())) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "CC.VALIDATION_FAILED",
                    "New password must differ from the current password");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        store.updatePassword(operator.id(), passwordEncoder.encode(newPassword), false, now);
        int revokedOthers = store.revokeOtherSessions(operator.id(), principal.sessionId(), now);
        audit.append(
                "OPERATOR",
                operator.id().toString(),
                "OPERATOR_PASSWORD_CHANGED",
                "OPERATOR",
                operator.id().toString(),
                Map.of(
                        "sessionId", principal.sessionId().toString(),
                        "revokedOtherSessions", Integer.toString(revokedOthers)));
        return revokedOthers;
    }

    public void logout(AuthenticatedSession session, String ipAddress) {
        sessions.revoke(session.principal().sessionId());
        audit.append(
                "OPERATOR",
                session.principal().operatorId().toString(),
                "OPERATOR_LOGOUT",
                "OPERATOR",
                session.principal().operatorId().toString(),
                Map.of("sessionId", session.principal().sessionId().toString()));
    }

    private void enforceThrottle(String kind, String email, UUID operatorId, Instant now, String auditKind) {
        Instant since = now.minus(FAILURE_WINDOW);
        if (store.countRecentFailures(kind, email, since) >= MAX_FAILURES) {
            audit.append(
                    "ANONYMOUS",
                    operatorId == null ? null : operatorId.toString(),
                    "OPERATOR_" + auditKind + "_THROTTLED",
                    "OPERATOR",
                    operatorId == null ? null : operatorId.toString(),
                    Map.of("email", email));
            throw new ApiException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "CC.RATE_LIMITED",
                    "Too many failed attempts; try again later");
        }
    }

    private static String normalizeEmail(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }

    public record LoginResult(boolean mfaRequired, String mfaToken, long expiresInSeconds) {}

    public record RecoveryResult(IssuedSession session, List<String> recoveryCodes) {}
}
