package com.authority.cc.editions.infrastructure.http;

import com.authority.cc.editions.application.EditionService;
import com.authority.cc.editions.domain.Edition;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.SessionContext;
import com.authority.cc.identity.application.SessionService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/operator/editions")
public class EditionController {

    private final EditionService editions;
    private final SessionService sessions;

    public EditionController(EditionService editions, SessionService sessions) {
        this.editions = editions;
        this.sessions = sessions;
    }

    @GetMapping
    public List<EditionView> list(@AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return editions.list().stream().map(EditionView::from).toList();
    }

    @PostMapping
    public EditionView create(
            @Valid @RequestBody CreateEditionRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return EditionView.from(editions.create(
                principal, request.code(), request.label(), request.description(), request.reason(), stepUpCode));
    }

    @PostMapping("/{code}/retire")
    public EditionView retire(
            @PathVariable String code,
            @Valid @RequestBody ActionReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return EditionView.from(editions.retire(principal, code, request.reason(), stepUpCode));
    }

    public record CreateEditionRequest(
            @NotBlank @Pattern(regexp = "^[a-z][a-z0-9-]{1,29}$") String code,
            @NotBlank @Size(max = 80) String label,
            @Size(max = 500) String description,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record ActionReasonRequest(@NotBlank @Size(min = 8, max = 500) String reason) {}

    public record EditionView(
            String code, String label, String description, String status, int sortOrder, Instant createdAt) {
        static EditionView from(Edition e) {
            return new EditionView(e.code(), e.label(), e.description(), e.status(), e.sortOrder(), e.createdAt());
        }
    }
}
