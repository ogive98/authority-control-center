package com.authority.cc.audit.infrastructure.http;

import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.audit.AuditService.AuditEventView;
import com.authority.cc.shared.audit.AuditService.AuditFilter;
import com.authority.cc.shared.error.ApiException;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/operator/audit")
public class AuditController {

    private static final Pattern TARGET_TYPE_PATTERN = Pattern.compile("^[A-Z][A-Z0-9_]{1,39}$");
    private static final Pattern ACTION_PATTERN = Pattern.compile("^[A-Z][A-Z0-9_]{1,79}$");
    private static final Pattern TARGET_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_.:-]{1,128}$");

    private final AuditService audit;

    public AuditController(AuditService audit) {
        this.audit = audit;
    }

    @GetMapping
    public Page list(
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String targetType,
            @RequestParam(required = false) String targetId,
            @RequestParam(required = false) String action,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireAuditRead(principal);
        int bounded = Math.max(1, Math.min(limit, 100));
        Long before = parseCursor(cursor);
        AuditFilter filter = parseFilter(targetType, targetId, action);
        List<AuditEventView> rows = audit.list(before, bounded + 1, filter);
        boolean hasMore = rows.size() > bounded;
        List<AuditEventView> page = hasMore ? rows.subList(0, bounded) : rows;
        String next = hasMore ? Long.toString(page.get(page.size() - 1).sequence()) : null;
        return new Page(page, next);
    }

    private static AuditFilter parseFilter(String rawTargetType, String rawTargetId, String rawAction) {
        String targetType = normalize(rawTargetType);
        String targetId = normalize(rawTargetId);
        String action = normalize(rawAction);
        if (targetType != null && !TARGET_TYPE_PATTERN.matcher(targetType).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Invalid targetType");
        }
        if (targetId != null && targetType == null) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "targetId requires targetType");
        }
        if (targetId != null && !TARGET_ID_PATTERN.matcher(targetId).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Invalid targetId");
        }
        if (action != null && !ACTION_PATTERN.matcher(action).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Invalid action");
        }
        if (targetType == null && targetId == null && action == null) {
            return AuditFilter.NONE;
        }
        return new AuditFilter(targetType, targetId, action);
    }

    private static String normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim();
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
