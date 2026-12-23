package com.authority.cc.identity.application;

import com.authority.cc.identity.domain.Operator;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.identity.domain.OperatorRole;
import com.authority.cc.identity.domain.SessionPolicy;
import com.authority.cc.identity.infrastructure.persistence.OperatorStore;
import com.authority.cc.identity.infrastructure.persistence.OperatorStore.SessionRecord;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.crypto.Hashing;
import com.authority.cc.shared.error.ApiException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Service;

@Service
public class SessionService {

    public static final String COOKIE_NAME = "cc_session";
    public static final Duration SESSION_TTL = Duration.ofMinutes(15);
    private static final String CSRF_HEADER = "X-CSRF-Token";

    private final OperatorStore store;
    private final AuditService audit;
    private final boolean cookieSecure;
    private final Duration sessionTtl;
    private final int maxSessions;

    public SessionService(
            OperatorStore store,
            AuditService audit,
            @Value("${cc.security.cookie-secure:false}") boolean cookieSecure,
            @Value("${cc.security.session-ttl:PT15M}") Duration sessionTtl,
            @Value("${cc.security.max-sessions:5}") int maxSessions) {
        this.store = store;
        this.audit = audit;
        this.cookieSecure = cookieSecure;
        this.sessionTtl = sessionTtl;
        this.maxSessions = maxSessions;
    }

    public IssuedSession create(Operator operator, String ipAddress, String userAgent) {
        String token = Hashing.randomToken(32);
        String csrfToken = Hashing.randomToken(32);
        UUID sessionId = UUID.randomUUID();
        Instant now = Instant.now();
        Instant expiresAt = now.plus(sessionTtl);
        store.insertSession(
                sessionId,
                operator.id(),
                Hashing.sha256Hex(token),
                Hashing.sha256Hex(csrfToken),
                now,
                expiresAt,
                ipAddress,
                userAgent);
        enforceSessionCap(operator.id(), sessionId, now);
        return new IssuedSession(token, csrfToken, expiresAt, principalOf(operator, sessionId));
    }

    private void enforceSessionCap(UUID operatorId, UUID createdSessionId, Instant now) {
        List<OperatorStore.ActiveSessionRow> active = store.listActiveSessions(operatorId, now);
        int evictions = SessionPolicy.evictionsNeeded(active.size(), maxSessions);
        if (evictions <= 0) {
            return;
        }
        int evicted = 0;
        for (OperatorStore.ActiveSessionRow row : active) {
            if (evicted >= evictions) {
                break;
            }
            if (row.sessionId().equals(createdSessionId)) {
                continue;
            }
            store.revokeSession(row.sessionId(), now);
            evicted++;
            audit.append(
                    "OPERATOR",
                    operatorId.toString(),
                    "OPERATOR_SESSION_EVICTED",
                    "OPERATOR",
                    operatorId.toString(),
                    Map.of(
                            "evictedSessionId", row.sessionId().toString(),
                            "maxSessions", Integer.toString(maxSessions)));
        }
    }

    public Optional<AuthenticatedSession> authenticate(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        Optional<SessionRecord> found = store.findSessionByTokenHash(Hashing.sha256Hex(token));
        if (found.isEmpty()) {
            return Optional.empty();
        }
        SessionRecord record = found.get();
        if (record.revokedAt() != null
                || !record.expiresAt().isAfter(Instant.now())
                || !record.operator().isActive()) {
            return Optional.empty();
        }
        return Optional.of(new AuthenticatedSession(
                principalOf(record.operator(), record.sessionId()), record.csrfHash()));
    }

    public void requireCsrf(HttpServletRequest request, AuthenticatedSession session) {
        String header = request.getHeader(CSRF_HEADER);
        if (header == null
                || header.isBlank()
                || !Hashing.constantTimeEquals(Hashing.sha256Hex(header.trim()), session.csrfHash())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CC.CSRF_INVALID", "Missing or invalid CSRF token");
        }
    }

    public void revoke(UUID sessionId) {
        store.revokeSession(sessionId, Instant.now());
    }

    public Optional<String> readSessionToken(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return Optional.empty();
        }
        for (Cookie cookie : cookies) {
            if (COOKIE_NAME.equals(cookie.getName())
                    && cookie.getValue() != null
                    && !cookie.getValue().isBlank()) {
                return Optional.of(cookie.getValue());
            }
        }
        return Optional.empty();
    }

    public ResponseCookie cookie(String token, Instant expiresAt) {
        Duration maxAge = Duration.between(Instant.now(), expiresAt);
        if (maxAge.isNegative()) {
            maxAge = Duration.ZERO;
        }
        return ResponseCookie.from(COOKIE_NAME, token)
                .httpOnly(true)
                .secure(cookieSecure)
                .sameSite("Strict")
                .path("/")
                .maxAge(maxAge)
                .build();
    }

    public ResponseCookie clearCookie() {
        return ResponseCookie.from(COOKIE_NAME, "")
                .httpOnly(true)
                .secure(cookieSecure)
                .sameSite("Strict")
                .path("/")
                .maxAge(Duration.ZERO)
                .build();
    }

    private static OperatorPrincipal principalOf(Operator operator, UUID sessionId) {
        Set<OperatorRole> roles = EnumSet.noneOf(OperatorRole.class);
        for (String role : operator.roles()) {
            try {
                roles.add(OperatorRole.valueOf(role.trim()));
            } catch (IllegalArgumentException ignored) {
                // rôle inconnu ignoré : moindre privilège
            }
        }
        return new OperatorPrincipal(
                operator.id(),
                sessionId,
                operator.email(),
                operator.displayName(),
                Set.copyOf(roles),
                operator.mustChangePassword());
    }

    public record IssuedSession(
            String token, String csrfToken, Instant expiresAt, OperatorPrincipal principal) {}

    public record AuthenticatedSession(OperatorPrincipal principal, String csrfHash) {}
}
