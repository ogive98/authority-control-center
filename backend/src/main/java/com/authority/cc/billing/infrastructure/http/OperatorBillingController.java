package com.authority.cc.billing.infrastructure.http;

import com.authority.cc.billing.application.BillingAdvancedService;
import com.authority.cc.billing.application.BillingAdvancedService.CreditNoteView;
import com.authority.cc.billing.application.BillingAdvancedService.CreditNotesPage;
import com.authority.cc.billing.application.BillingAdvancedService.ExportedAccounting;
import com.authority.cc.billing.application.BillingAdvancedService.ReminderView;
import com.authority.cc.billing.application.BillingService;
import com.authority.cc.billing.application.BillingService.InvoiceView;
import com.authority.cc.billing.application.BillingService.InvoicesPage;
import com.authority.cc.billing.application.BillingService.Overview;
import com.authority.cc.billing.application.BillingService.PlanView;
import com.authority.cc.billing.application.BillingService.PlansPage;
import com.authority.cc.billing.application.BillingService.SubscriptionView;
import com.authority.cc.billing.application.BillingService.SubscriptionsPage;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.SessionContext;
import com.authority.cc.identity.application.SessionService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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
@RequestMapping("/control/v1/operator/billing")
public class OperatorBillingController {

    private final BillingService billing;
    private final BillingAdvancedService advanced;
    private final SessionService sessions;

    public OperatorBillingController(
            BillingService billing, BillingAdvancedService advanced, SessionService sessions) {
        this.billing = billing;
        this.advanced = advanced;
        this.sessions = sessions;
    }

    @GetMapping("/overview")
    public Overview overview(
            @RequestParam(required = false) String edition, @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return billing.overview(edition);
    }

    @GetMapping("/plans")
    public PlansPage plans(
            @RequestParam(required = false) String edition,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return billing.plans(edition, status, cursor, limit);
    }

    @PostMapping("/plans")
    public PlanView createPlan(
            @Valid @RequestBody CreatePlanRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return billing.createPlan(
                principal,
                request.code(),
                request.name(),
                request.editionCode(),
                request.currency(),
                request.interval(),
                request.unitAmountMinor(),
                request.taxRateBp(),
                request.reason(),
                stepUpCode,
                idempotencyKey);
    }

    @PostMapping("/plans/{id}/retire")
    public PlanView retirePlan(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return billing.retirePlan(principal, id, request.reason(), stepUpCode, idempotencyKey);
    }

    @GetMapping("/subscriptions")
    public SubscriptionsPage subscriptions(
            @RequestParam(required = false) String edition,
            @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return billing.subscriptions(edition, customerId, status, cursor, limit);
    }

    @PostMapping("/subscriptions")
    public SubscriptionView createSubscription(
            @Valid @RequestBody CreateSubscriptionRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return billing.createSubscription(
                principal,
                request.customerId(),
                request.planId(),
                request.quantity(),
                request.startsOn(),
                request.reason(),
                stepUpCode,
                idempotencyKey);
    }

    @PostMapping("/subscriptions/{id}/end")
    public SubscriptionView endSubscription(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return billing.endSubscription(principal, id, request.reason(), stepUpCode, idempotencyKey);
    }

    @GetMapping("/invoices")
    public InvoicesPage invoices(
            @RequestParam(required = false) String edition,
            @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Boolean overdue,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return billing.invoices(edition, customerId, status, overdue, cursor, limit);
    }

    @PostMapping("/invoices")
    public InvoiceView createInvoice(
            @Valid @RequestBody CreateInvoiceRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return billing.createInvoice(
                principal,
                request.subscriptionId(),
                request.periodStart(),
                request.periodEnd(),
                request.reason(),
                stepUpCode,
                idempotencyKey);
    }

    @GetMapping("/invoices/{id}")
    public InvoiceView invoice(@PathVariable UUID id, @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return billing.invoice(id);
    }

    @PostMapping("/invoices/{id}/issue")
    public InvoiceView issueInvoice(
            @PathVariable UUID id,
            @Valid @RequestBody IssueInvoiceRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return billing.issueInvoice(
                principal, id, request.dueDate(), request.cgvVersion(), request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/invoices/{id}/void")
    public InvoiceView voidInvoice(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return billing.voidInvoice(principal, id, request.reason(), stepUpCode, idempotencyKey);
    }

    @PostMapping("/invoices/{id}/payments")
    public InvoiceView recordPayment(
            @PathVariable UUID id,
            @Valid @RequestBody RecordPaymentRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return billing.recordPayment(
                principal,
                id,
                request.amountMinor(),
                request.method(),
                request.reference(),
                request.receivedOn(),
                request.note(),
                request.reason(),
                request.currency(),
                stepUpCode,
                idempotencyKey);
    }

    @PostMapping("/invoices/{id}/credit-notes")
    public CreditNoteView issueCreditNote(
            @PathVariable UUID id,
            @Valid @RequestBody CreditNoteRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return advanced.issueCreditNote(
                principal, id, request.subtotalMinor(), request.reason(), stepUpCode, idempotencyKey);
    }

    @GetMapping("/credit-notes")
    public CreditNotesPage creditNotes(
            @RequestParam(required = false) String edition,
            @RequestParam(required = false) UUID invoiceId,
            @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return advanced.creditNotes(edition, invoiceId, customerId, cursor, limit);
    }

    @GetMapping("/credit-notes/{id}")
    public CreditNoteView creditNote(@PathVariable UUID id, @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return advanced.creditNote(id);
    }

    @PostMapping("/invoices/{id}/reminders")
    public ReminderView sendReminder(
            @PathVariable UUID id,
            @Valid @RequestBody ReasonRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        return advanced.sendReminder(principal, id, request.reason(), stepUpCode, idempotencyKey);
    }

    @GetMapping("/invoices/{id}/reminders")
    public List<ReminderView> reminders(@PathVariable UUID id, @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return advanced.reminders(id);
    }

    @GetMapping("/accounting-export")
    public ResponseEntity<String> accountingExport(
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to,
            @RequestParam(required = false) String currency,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        ExportedAccounting exported = advanced.exportAccounting(principal, from, to, currency);
        String filename = "billing-accounting-" + from + "-" + to + ".csv";
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .header("X-Report-Row-Count", String.valueOf(exported.rowCount()))
                .header("X-Report-Truncated", String.valueOf(exported.truncated()))
                .header("X-Export-SHA256", exported.sha256())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(exported.csv());
    }

    public record CreatePlanRequest(
            @NotBlank @Size(max = 40) String code,
            @NotBlank @Size(max = 120) String name,
            @Size(max = 30) String editionCode,
            @NotBlank @Size(max = 10) String currency,
            @NotBlank @Size(max = 10) String interval,
            @NotNull @Min(0) @Max(100_000_000_000L) Long unitAmountMinor,
            @Min(0) @Max(3000) Integer taxRateBp,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record ReasonRequest(@NotBlank @Size(min = 8, max = 500) String reason) {}

    public record CreateSubscriptionRequest(
            @NotNull UUID customerId,
            @NotNull UUID planId,
            @Min(1) @Max(1000) Integer quantity,
            LocalDate startsOn,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record CreateInvoiceRequest(
            @NotNull UUID subscriptionId,
            @NotNull LocalDate periodStart,
            @NotNull LocalDate periodEnd,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record IssueInvoiceRequest(
            LocalDate dueDate,
            @Size(max = 20) String cgvVersion,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record RecordPaymentRequest(
            @NotNull @Positive Long amountMinor,
            @NotBlank @Size(max = 40) String method,
            @Size(max = 120) String reference,
            LocalDate receivedOn,
            @Size(max = 300) String note,
            @Size(max = 10) String currency,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record CreditNoteRequest(
            @NotNull @Positive Long subtotalMinor,
            @NotBlank @Size(min = 8, max = 500) String reason) {}
}
