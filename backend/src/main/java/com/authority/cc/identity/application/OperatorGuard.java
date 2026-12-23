package com.authority.cc.identity.application;

import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.shared.error.ApiException;
import org.springframework.http.HttpStatus;

public final class OperatorGuard {

    private OperatorGuard() {}

    public static void requireWrite(OperatorPrincipal principal) {
        requireSession(principal);
        if (!principal.permissions().contains("write")) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CC.FORBIDDEN", "Operator lacks write permission");
        }
    }

    public static void requireRead(OperatorPrincipal principal) {
        requireSession(principal);
        if (!principal.permissions().contains("read")) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CC.FORBIDDEN", "Operator lacks read permission");
        }
    }

    public static void requireAdmin(OperatorPrincipal principal) {
        requireSession(principal);
        if (!principal.permissions().contains("admin")) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CC.FORBIDDEN", "Operator lacks admin permission");
        }
    }

    public static void requireAuditRead(OperatorPrincipal principal) {
        requireSession(principal);
        if (!principal.permissions().contains("audit.read")) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CC.FORBIDDEN", "Operator lacks audit.read permission");
        }
    }

    private static void requireSession(OperatorPrincipal principal) {
        if (principal == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "CC.SESSION_REQUIRED", "Authentication required");
        }
        if (principal.mustChangePassword()) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "CC.PASSWORD_CHANGE_REQUIRED",
                    "Password change is required before using the console");
        }
    }
}
