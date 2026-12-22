package com.authority.cc.identity.infrastructure.http;

import com.authority.cc.identity.application.AuthService;
import com.authority.cc.identity.application.AuthService.LoginResult;
import com.authority.cc.identity.application.AuthService.RecoveryResult;
import com.authority.cc.identity.application.SessionContext;
import com.authority.cc.identity.application.SessionService;
import com.authority.cc.identity.application.SessionService.AuthenticatedSession;
import com.authority.cc.identity.application.SessionService.IssuedSession;
import com.authority.cc.identity.domain.OperatorPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/operator/auth")
public class AuthController {

    private final AuthService authService;
    private final SessionService sessions;

    public AuthController(AuthService authService, SessionService sessions) {
        this.authService = authService;
        this.sessions = sessions;
    }

    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        LoginResult result = authService.login(
                request.email(), request.password(), clientIp(http), http.getHeader(HttpHeaders.USER_AGENT));
        return new LoginResponse(result.mfaRequired(), result.mfaToken(), result.expiresInSeconds());
    }

    @PostMapping("/mfa/verify")
    public ResponseEntity<SessionResponse> verifyMfa(
            @Valid @RequestBody MfaVerifyRequest request, HttpServletRequest http, HttpServletResponse response) {
        IssuedSession issued = authService.verifyMfa(
                request.mfaToken(), request.code(), clientIp(http), http.getHeader(HttpHeaders.USER_AGENT));
        response.addHeader(
                HttpHeaders.SET_COOKIE, sessions.cookie(issued.token(), issued.expiresAt()).toString());
        return ResponseEntity.ok(new SessionResponse(
                OperatorView.from(issued.principal()),
                issued.principal().permissions(),
                issued.csrfToken(),
                issued.expiresAt()));
    }

    @PostMapping("/recovery")
    public ResponseEntity<RecoveryResponse> recovery(
            @Valid @RequestBody RecoveryRequest request, HttpServletRequest http, HttpServletResponse response) {
        RecoveryResult result = authService.recovery(
                request.email(), request.recoveryCode(), clientIp(http), http.getHeader(HttpHeaders.USER_AGENT));
        IssuedSession issued = result.session();
        response.addHeader(
                HttpHeaders.SET_COOKIE, sessions.cookie(issued.token(), issued.expiresAt()).toString());
        return ResponseEntity.ok(new RecoveryResponse(
                OperatorView.from(issued.principal()),
                issued.principal().permissions(),
                issued.csrfToken(),
                issued.expiresAt(),
                result.recoveryCodes()));
    }

    @PostMapping("/password")
    public ResponseEntity<Void> changePassword(
            @Valid @RequestBody ChangePasswordRequest request, HttpServletRequest http) {
        AuthenticatedSession session = SessionContext.require(http);
        sessions.requireCsrf(http, session);
        authService.changePassword(session.principal(), request.currentPassword(), request.newPassword());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest http, HttpServletResponse response) {
        AuthenticatedSession session = SessionContext.require(http);
        sessions.requireCsrf(http, session);
        authService.logout(session, clientIp(http));
        response.addHeader(HttpHeaders.SET_COOKIE, sessions.clearCookie().toString());
        return ResponseEntity.noContent().build();
    }

    private static String clientIp(HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        return remote == null ? "unknown" : remote;
    }

    public record LoginRequest(@NotBlank @Size(max = 254) String email, @NotBlank @Size(max = 200) String password) {}

    public record LoginResponse(boolean mfaRequired, String mfaToken, long expiresInSeconds) {}

    public record MfaVerifyRequest(
            @NotBlank @Size(max = 512) String mfaToken, @NotBlank @Pattern(regexp = "\\d{6}") String code) {}

    public record RecoveryRequest(
            @NotBlank @Size(max = 254) String email, @NotBlank @Size(max = 40) String recoveryCode) {}

    public record ChangePasswordRequest(
            @NotBlank @Size(max = 200) String currentPassword, @NotBlank @Size(max = 200) String newPassword) {}

    public record SessionResponse(
            OperatorView operator, List<String> permissions, String csrfToken, Instant expiresAt) {}

    public record RecoveryResponse(
            OperatorView operator,
            List<String> permissions,
            String csrfToken,
            Instant expiresAt,
            List<String> recoveryCodes) {}

    public record OperatorView(UUID id, String email, String displayName, List<String> roles, boolean mustChangePassword) {
        public static OperatorView from(OperatorPrincipal principal) {
            return new OperatorView(
                    principal.operatorId(),
                    principal.email(),
                    principal.displayName(),
                    principal.roles().stream().map(Enum::name).sorted().toList(),
                    principal.mustChangePassword());
        }
    }
}
