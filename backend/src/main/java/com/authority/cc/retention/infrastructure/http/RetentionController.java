package com.authority.cc.retention.infrastructure.http;

import com.authority.cc.identity.application.SessionContext;
import com.authority.cc.identity.application.SessionService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.retention.application.RetentionService;
import com.authority.cc.retention.application.RetentionService.PurgeResult;
import com.authority.cc.retention.application.RetentionService.RetentionStatus;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/operator/retention")
public class RetentionController {

    private final RetentionService retention;
    private final SessionService sessions;

    public RetentionController(RetentionService retention, SessionService sessions) {
        this.retention = retention;
        this.sessions = sessions;
    }

    @GetMapping("/status")
    public RetentionStatus status(@AuthenticationPrincipal OperatorPrincipal principal) {
        return retention.status(principal);
    }

    @PostMapping("/purge")
    public PurgeResult purge(
            @Valid @RequestBody PurgeRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return retention.purge(principal, request.reason(), stepUpCode, idempotencyKey);
    }

    public record PurgeRequest(@NotBlank @Size(min = 8, max = 500) String reason) {}
}