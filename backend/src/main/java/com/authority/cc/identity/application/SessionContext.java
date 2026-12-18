package com.authority.cc.identity.application;

import com.authority.cc.identity.application.SessionService.AuthenticatedSession;
import com.authority.cc.shared.error.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Optional;
import org.springframework.http.HttpStatus;

public final class SessionContext {

    public static final String ATTRIBUTE = "cc.authenticatedSession";

    private SessionContext() {}

    public static Optional<AuthenticatedSession> find(HttpServletRequest request) {
        Object value = request.getAttribute(ATTRIBUTE);
        if (value instanceof AuthenticatedSession session) {
            return Optional.of(session);
        }
        return Optional.empty();
    }

    public static AuthenticatedSession require(HttpServletRequest request) {
        return find(request)
                .orElseThrow(() ->
                        new ApiException(HttpStatus.UNAUTHORIZED, "CC.SESSION_REQUIRED", "Authentication required"));
    }
}
