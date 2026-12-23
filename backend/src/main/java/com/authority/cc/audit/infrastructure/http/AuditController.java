package com.authority.cc.audit.infrastructure.http;

import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.audit.AuditService.AuditEventView;
import com.authority.cc.shared.error.ApiException;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/operator/audit")
public class AuditController {

    private final AuditService audit;

    public AuditController(AuditService audit) {
        this.audit = audit;
    }

    @GetMapping
    public Page list(
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "25") int limit,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireAuditRead(principal);
        int bounded = Math.max(1, Math.min(limit, 100));
        Long before = parseCursor(cursor);
        List<AuditEventView> rows = audit.list(before, bounded + 1);
        boolean hasMore = rows.size() > bounded;
        List<AuditEventView> page = hasMore ? rows.subList(0, bounded) : rows;
        String next = hasMore ? Long.toString(page.get(page.size() - 1).sequence()) : null;
        return new Page(page, next);
    }

    private static Long parseCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(cursor.trim());
        } catch (NumberFormatException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Invalid cursor");
        }
    }

    public record Page(List<AuditEventView> items, String nextCursor) {}
}
