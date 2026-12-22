package com.authority.cc.support.infrastructure.http;

import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.SessionContext;
import com.authority.cc.identity.application.SessionService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.support.application.SupportService;
import com.authority.cc.support.application.SupportService.ArticleView;
import com.authority.cc.support.application.SupportService.ArticlesPage;
import com.authority.cc.support.application.SupportService.ConsentView;
import com.authority.cc.support.application.SupportService.CustomerHistoryView;
import com.authority.cc.support.application.SupportService.DiagnosticsView;
import com.authority.cc.support.application.SupportService.InterventionView;
import com.authority.cc.support.application.SupportService.OverviewView;
import com.authority.cc.support.application.SupportService.TicketDetail;
import com.authority.cc.support.application.SupportService.TicketsPage;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/operator/support")
public class OperatorSupportController {

    private final SupportService support;
    private final SessionService sessions;

    public OperatorSupportController(SupportService support, SessionService sessions) {
        this.support = support;
        this.sessions = sessions;
    }

    @GetMapping("/overview")
    public OverviewView overview(@AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return support.overview();
    }

    @GetMapping("/incidents")
    public TicketsPage incidents(
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return support.incidents(cursor, limit);
    }

    @GetMapping("/tickets")
    public TicketsPage tickets(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) UUID instanceId,
            @RequestParam(required = false) UUID assignedTo,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return support.tickets(status, priority, customerId, instanceId, assignedTo, cursor, limit);
    }

    @PostMapping("/tickets")
    public TicketDetail createTicket(
            @Valid @RequestBody CreateTicketRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return support.createTicket(
                principal, request.customerId(), request.instanceId(), request.subject(), request.description(),
                request.category(), request.priority(), request.reason(), stepUpCode, idempotencyKey);
    }

    @GetMapping("/tickets/{id}")
    public TicketDetail ticket(@PathVariable UUID id, @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return support.ticket(id);
    }

    @PostMapping("/tickets/{id}/assign")
    public TicketDetail assign(
            @PathVariable UUID id,
            @Valid @RequestBody AssignRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return support.assignTicket(
                principal, id, request.assigneeId(), request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/tickets/{id}/priority")
    public TicketDetail changePriority(
            @PathVariable UUID id,
            @Valid @RequestBody PriorityRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return support.changePriority(
                principal, id, request.priority(), request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/tickets/{id}/comments")
    public TicketDetail comment(
            @PathVariable UUID id,
            @Valid @RequestBody CommentRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return support.addComment(
                principal, id, request.body(), request.customerVisible(), request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/tickets/{id}/status")
    public TicketDetail changeStatus(
            @PathVariable UUID id,
            @Valid @RequestBody StatusRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return support.changeStatus(
                principal, id, request.status(), request.resolutionSummary(), request.reason(), stepUpCode,
                idempotencyKey);
    }

    @PostMapping("/tickets/{id}/satisfaction")
    public TicketDetail satisfaction(
            @PathVariable UUID id,
            @Valid @RequestBody SatisfactionRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return support.recordSatisfaction(
                principal, id, request.score(), request.comment(), request.reason(), stepUpCode, idempotencyKey);
    }

    @GetMapping("/tickets/{id}/diagnostics")
    public DiagnosticsView diagnostics(@PathVariable UUID id, @AuthenticationPrincipal OperatorPrincipal principal) {
        return support.diagnostics(principal, id);
    }

    @PostMapping("/tickets/{id}/diagnostic-consents")
    public ConsentView grantConsent(
            @PathVariable UUID id,
            @Valid @RequestBody ConsentRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return support.grantConsent(
                principal, id, request.instanceId(), request.scope(), request.validUntil(), request.reason(), stepUpCode,
                idempotencyKey);
    }

    @PostMapping("/diagnostic-consents/{id}/revoke")
    public ConsentView revokeConsent(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return support.revokeConsent(principal, id, request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/tickets/{id}/interventions")
    public InterventionView createIntervention(
            @PathVariable UUID id,
            @Valid @RequestBody InterventionRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return support.createIntervention(
                principal, id, request.kind(), request.instanceId(), request.summary(), request.startedAt(),
                request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/interventions/{id}/complete")
    public InterventionView completeIntervention(
            @PathVariable UUID id,
            @Valid @RequestBody CompleteInterventionRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return support.completeIntervention(
                principal, id, request.report(), request.endedAt(), request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/interventions/{id}/cancel")
    public InterventionView cancelIntervention(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return support.cancelIntervention(principal, id, request.reason(), stepUpCode, idempotencyKey);
    }

    @GetMapping("/customers/{customerId}/history")
    public CustomerHistoryView customerHistory(
            @PathVariable UUID customerId, @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return support.customerHistory(customerId);
    }

    @GetMapping("/articles")
    public ArticlesPage articles(
            @RequestParam(required = false) String audience,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return support.articles(audience, status, cursor, limit);
    }

    @PostMapping("/articles")
    public ArticleView createArticle(
            @Valid @RequestBody CreateArticleRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return support.createArticle(
                principal, request.slug(), request.title(), request.body(), request.audience(), request.reason(),
                stepUpCode, idempotencyKey);
    }

    @PostMapping("/articles/{id}/publish")
    public ArticleView publishArticle(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return support.publishArticle(principal, id, request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/articles/{id}/withdraw")
    public ArticleView withdrawArticle(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return support.withdrawArticle(principal, id, request.reason(), stepUpCode, idempotencyKey);
    }

    public record ReasonRequest(@NotBlank @Size(min = 8, max = 500) String reason) {}

    public record CreateTicketRequest(
            @NotNull UUID customerId,
            UUID instanceId,
            @NotBlank @Size(max = 160) String subject,
            @NotBlank @Size(max = 4000) String description,
            @NotBlank @Size(max = 20) String category,
            @NotBlank @Size(max = 10) String priority,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record AssignRequest(
            @NotNull UUID assigneeId,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record PriorityRequest(
            @NotBlank @Size(max = 10) String priority,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record CommentRequest(
            @NotBlank @Size(max = 4000) String body,
            Boolean customerVisible,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record StatusRequest(
            @NotBlank @Size(max = 30) String status,
            @Size(max = 1000) String resolutionSummary,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record SatisfactionRequest(
            @NotNull Integer score,
            @Size(max = 1000) String comment,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record ConsentRequest(
            @NotNull UUID instanceId,
            @NotBlank @Size(max = 20) String scope,
            @NotBlank @Size(max = 40) String validUntil,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record InterventionRequest(
            @NotBlank @Size(max = 30) String kind,
            UUID instanceId,
            @NotBlank @Size(max = 500) String summary,
            @Size(max = 40) String startedAt,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record CompleteInterventionRequest(
            @NotBlank @Size(max = 2000) String report,
            @Size(max = 40) String endedAt,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record CreateArticleRequest(
            @NotBlank @Size(max = 60) String slug,
            @NotBlank @Size(max = 160) String title,
            @NotBlank @Size(max = 10000) String body,
            @NotBlank @Size(max = 20) String audience,
            @NotBlank @Size(min = 8, max = 500) String reason) {}
}
