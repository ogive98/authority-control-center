package com.authority.cc.portal.application;

import com.authority.cc.customers.application.CustomerService;
import com.authority.cc.customers.domain.PlatformCustomer;
import com.authority.cc.portal.domain.PortalAccount;
import com.authority.cc.portal.domain.PortalRules;
import com.authority.cc.portal.infrastructure.persistence.PortalStore;
import com.authority.cc.portal.infrastructure.persistence.PortalStore.PortalSessionRow;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.crypto.Hashing;
import com.authority.cc.shared.error.ApiException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PortalAccountService {

    public static final String COOKIE_NAME = "cc_portal_session";
    private static final String CSRF_HEADER = "X-CSRF-Token";

    private final PortalStore store;
    private final CustomerService customers;
    private final PasswordEncoder passwordEncoder;
    private final AuditService audit;
    private final boolean cookieSecure;
    private final Duration sessionTtl;
    private final String dummyHash;

    public PortalAccountService(
            PortalStore store,
            CustomerService customers,
            PasswordEncoder passwordEncoder,
            AuditService audit,
            @Value("${cc.security.cookie-secure:false}") boolean cookieSecure,
            @Value("${cc.portal.session-ttl:PT24H}") Duration sessionTtl) {
        this.store = store;
        this.customers = customers;
        this.passwordEncoder = passwordEncoder;
        this.audit = audit;
        this.cookieSecure = cookieSecure;
        this.sessionTtl = sessionTtl;
        this.dummyHash = passwordEncoder.encode("cc-portal-dummy-password-placeholder");
    }

    @Transactional
    public PortalAuthResult register(
            String rawCompanyName,
            String rawDisplayName,
            String rawEmail,
            String password,
            String ipAddress,
            String userAgent) {
        String companyName = requireText(rawCompanyName, 120, "Company name");
        String displayName = requireText(rawDisplayName, 120, "Display name");
        String email = PortalRules.normalizeEmail(rawEmail);
        if (!PortalRules.isValidEmail(email)) {
            throw invalid("Invalid email address");
        }
        if (!PortalRules.isValidPassword(password)) {
            throw invalid("Password must contain 12 to 200 characters");
        }
        if (store.findAccountByEmail(email).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "An account already exists for this email");
        }
        Instant now = Instant.now();
        UUID accountId = UUID.randomUUID();
        PlatformCustomer customer = customers.provision(
                accountId, "CUSTOMER", companyName, email, "Inscription portail public");
        PortalAccount account = new PortalAccount(
                accountId,
                customer.id(),
                email,
                passwordEncoder.encode(password),
                displayName,
                PortalAccount.STATUS_ACTIVE,
                now,
                now);
        store.insertAccount(account);
        store.updateLastLogin(accountId, now);
        audit.append(
                "CUSTOMER",
                accountId.toString(),
                "PORTAL_ACCOUNT_REGISTERED",
                "PORTAL_ACCOUNT",
                accountId.toString(),
                Map.of("customerId", customer.id().toString()));
        PortalAuthResult session = openSession(account, customer.name(), ipAddress, userAgent);
        return new PortalAuthResult(
                account, customer.id(), customer.name(), session.token(), session.csrfToken(), session.expiresAt());
    }

    @Transactional(noRollbackFor = ApiException.class)
    public PortalAuthResult login(String rawEmail, String password, String ipAddress, String userAgent) {
        String email = PortalRules.normalizeEmail(rawEmail);
        Optional<PortalAccount> found = store.findAccountByEmail(email);
        boolean passwordOk = found.isPresent()
                && password != null
                && password.length() <= 200
                && passwordEncoder.matches(password, found.get().passwordHash());
        if (found.isEmpty()) {
            passwordEncoder.matches(password == null ? "" : password, dummyHash);
        }
        if (!passwordOk) {
            audit.appendAlways(
                    "ANONYMOUS",
                    null,
                    "PORTAL_LOGIN_FAILED",
                    "PORTAL_ACCOUNT",
                    found.map(a -> a.id().toString()).orElse(null),
                    Map.of("reason", "INVALID_CREDENTIALS", "email", email));
            throw new ApiException(HttpStatus.UNAUTHORIZED, "CC.INVALID_CREDENTIALS", "Invalid email or password");
        }
        PortalAccount account = found.get();
        if (!account.isActive()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CC.ACCOUNT_DISABLED", "Customer account is disabled");
        }
        PlatformCustomer customer = customers.require(account.customerId());
        if (!"ACTIVE".equals(customer.status())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CC.ACCOUNT_DISABLED", "Customer account is disabled");
        }
        Instant now = Instant.now();
        store.updateLastLogin(account.id(), now);
        audit.append(
                "CUSTOMER",
                account.id().toString(),
                "PORTAL_LOGGED_IN",
                "PORTAL_ACCOUNT",
                account.id().toString(),
                Map.of());
        PortalAuthResult session = openSession(account, customer.name(), ipAddress, userAgent);
        return new PortalAuthResult(
                account, customer.id(), customer.name(), session.token(), session.csrfToken(), session.expiresAt());
    }

    @Transactional
    public void logout(HttpServletRequest http, AuthenticatedPortalSession session) {
        requireCsrf(http, session);
        Instant now = Instant.now();
        store.revokeSession(session.row().id(), now);
        audit.append(
                "CUSTOMER",
                session.account().id().toString(),
                "PORTAL_LOGGED_OUT",
                "PORTAL_ACCOUNT",
                session.account().id().toString(),
                Map.of());
    }

    @Transactional
    public String rotateCsrf(AuthenticatedPortalSession session) {
        String csrfToken = Hashing.randomToken(32);
        if (store.updateSessionCsrfHash(session.row().id(), Hashing.sha256Hex(csrfToken)) != 1) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "CC.SESSION_REQUIRED", "Authentication required");
        }
        return csrfToken;
    }

    public AuthenticatedPortalSession authenticate(HttpServletRequest http) {
        String token = readSessionToken(http);
        if (token == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "CC.SESSION_REQUIRED", "Authentication required");
        }
        PortalSessionRow row = store.findSessionByTokenHash(Hashing.sha256Hex(token))
                .orElseThrow(() -> new ApiException(
                        HttpStatus.UNAUTHORIZED, "CC.SESSION_REQUIRED", "Authentication required"));
        if (row.revokedAt() != null || !row.expiresAt().isAfter(Instant.now())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "CC.SESSION_REQUIRED", "Authentication required");
        }
        PortalAccount account = store.findAccountById(row.accountId())
                .filter(PortalAccount::isActive)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.UNAUTHORIZED, "CC.SESSION_REQUIRED", "Authentication required"));
        PlatformCustomer customer = customers.require(account.customerId());
        if (!"ACTIVE".equals(customer.status())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CC.ACCOUNT_DISABLED", "Customer account is disabled");
        }
        return new AuthenticatedPortalSession(account, customer, row);
    }

    public void requireCsrf(HttpServletRequest request, AuthenticatedPortalSession session) {
        String header = request.getHeader(CSRF_HEADER);
        if (header == null
                || header.isBlank()
                || !Hashing.constantTimeEquals(Hashing.sha256Hex(header.trim()), session.row().csrfHash())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CC.CSRF_INVALID", "Missing or invalid CSRF token");
        }
    }

    public ResponseCookie cookie(String token, Instant expiresAt) {
        Duration maxAge = Duration.between(Instant.now(), expiresAt);
        if (maxAge.isNegative()) {
            maxAge = Duration.ZERO;
        }
        return ResponseCookie.from(COOKIE_NAME, token)
                .httpOnly(true)
                .secure(cookieSecure)
                .sameSite("Lax")
                .path("/")
                .maxAge(maxAge)
                .build();
    }

    public ResponseCookie clearCookie() {
        return ResponseCookie.from(COOKIE_NAME, "")
                .httpOnly(true)
                .secure(cookieSecure)
                .sameSite("Lax")
                .path("/")
                .maxAge(Duration.ZERO)
                .build();
    }

    private PortalAuthResult openSession(
            PortalAccount account, String customerName, String ipAddress, String userAgent) {
        String token = Hashing.randomToken(32);
        String csrfToken = Hashing.randomToken(32);
        UUID sessionId = UUID.randomUUID();
        Instant now = Instant.now();
        Instant expiresAt = now.plus(sessionTtl);
        store.insertSession(
                sessionId,
                account.id(),
                Hashing.sha256Hex(token),
                Hashing.sha256Hex(csrfToken),
                now,
                expiresAt,
                ipAddress,
                userAgent);
        audit.append(
                "CUSTOMER",
                account.id().toString(),
                "PORTAL_SESSION_OPENED",
                "PORTAL_ACCOUNT",
                account.id().toString(),
                Map.of("sessionId", sessionId.toString()));
        return new PortalAuthResult(account, account.customerId(), customerName, token, csrfToken, expiresAt);
    }

    private static String readSessionToken(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (COOKIE_NAME.equals(cookie.getName())
                    && cookie.getValue() != null
                    && !cookie.getValue().isBlank()) {
                return cookie.getValue();
            }
        }
        return null;
    }

    private static String requireText(String raw, int max, String label) {
        try {
            return PortalRules.requireText(raw, max, label);
        } catch (IllegalArgumentException e) {
            throw invalid(e.getMessage());
        }
    }

    private static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", detail);
    }

    public record PortalAuthResult(
            PortalAccount account,
            UUID customerId,
            String customerName,
            String token,
            String csrfToken,
            Instant expiresAt) {}

    public record AuthenticatedPortalSession(
            PortalAccount account, PlatformCustomer customer, PortalSessionRow row) {
        public Instant expiresAt() {
            return row.expiresAt();
        }
    }
}
