package com.authority.cc.audit.infrastructure.http;

import com.authority.cc.audit.application.AuditAnchorService;
import com.authority.cc.audit.application.AuditAnchorService.AnchorView;
import com.authority.cc.audit.application.AuditAnchorService.AnchorsPage;
import com.authority.cc.audit.application.AuditAnchorService.ExportedAnchors;
import com.authority.cc.identity.application.SessionContext;
import com.authority.cc.identity.application.SessionService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.shared.error.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/operator/audit/anchors")
public class AuditAnchorController {

    private static final MediaType NDJSON = MediaType.parseMediaType("application/x-ndjson;charset=UTF-8");

    private final AuditAnchorService anchors;
    private final SessionService sessions;

    public AuditAnchorController(AuditAnchorService anchors, SessionService sessions) {
        this.anchors = anchors;
        this.sessions = sessions;
    }

    @GetMapping
    public AnchorsPage page(
            @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String before,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        if (limit < 1 || limit > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "limit must be between 1 and 100");
        }
        Long beforeSequence = null;
        if (before != null && !before.isBlank()) {
            if (!before.trim().matches("[0-9]{1,18}")) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "before must be a sequence");
            }
            beforeSequence = Long.parseLong(before.trim());
        }
        return anchors.page(principal, limit, beforeSequence);
    }

    @PostMapping
    public AnchorView seal(
            @Valid @RequestBody SealRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return anchors.sealManual(principal, request.reason(), stepUpCode, idempotencyKey);
    }

    @GetMapping("/export")
    public ResponseEntity<String> export(@AuthenticationPrincipal OperatorPrincipal principal) {
        ExportedAnchors exported = anchors.exportJsonl(principal);
        String filename = "audit-anchors-" + LocalDate.now() + ".jsonl";
        return ResponseEntity.ok()
                .contentType(NDJSON)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .header("X-Report-Row-Count", String.valueOf(exported.rowCount()))
                .header("X-Report-Truncated", "false")
                .body(exported.jsonl());
    }

    public record SealRequest(@NotBlank @Size(min = 8, max = 500) String reason) {}
}
