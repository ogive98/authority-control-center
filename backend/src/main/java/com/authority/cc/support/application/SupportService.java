package com.authority.cc.support.application;

import com.authority.cc.customers.application.CustomerService;
import com.authority.cc.customers.domain.PlatformCustomer;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.StepUpService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.instances.application.InstanceService;
import com.authority.cc.instances.domain.ManagedInstance;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.error.ApiException;
import com.authority.cc.support.domain.SupportCodes;
import com.authority.cc.support.infrastructure.persistence.SupportStore;
import com.authority.cc.support.infrastructure.persistence.SupportStore.ArticleRow;
import com.authority.cc.support.infrastructure.persistence.SupportStore.ArticleWrite;
import com.authority.cc.support.infrastructure.persistence.SupportStore.ConsentRow;
import com.authority.cc.support.infrastructure.persistence.SupportStore.ConsentWrite;
import com.authority.cc.support.infrastructure.persistence.SupportStore.EventRow;
import com.authority.cc.support.infrastructure.persistence.SupportStore.EventWrite;
import com.authority.cc.support.infrastructure.persistence.SupportStore.InterventionRow;
import com.authority.cc.support.infrastructure.persistence.SupportStore.InterventionWrite;
import com.authority.cc.support.infrastructure.persistence.SupportStore.RegistrySnapshot;
import com.authority.cc.support.infrastructure.persistence.SupportStore.TelemetryRow;
import com.authority.cc.support.infrastructure.persistence.SupportStore.TicketRow;
import com.authority.cc.support.infrastructure.persistence.SupportStore.TicketWrite;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Support & Customer Success (CC-ADR-019) : tickets, SLA dérivés, diagnostic sous consentement, interventions, documentation. */
@Service
public class SupportService {

    private static final String OP_TICKET_CREATE = "SUPPORT_TICKET_CREATE";
    private static final String OP_TICKET_ASSIGN = "SUPPORT_TICKET_ASSIGN";
    private static final String OP_TICKET_PRIORITY = "SUPPORT_TICKET_PRIORITY";
    private static final String OP_TICKET_COMMENT = "SUPPORT_TICKET_COMMENT";
    private static final String OP_TICKET_STATUS = "SUPPORT_TICKET_STATUS";
    private static final String OP_TICKET_SATISFACTION = "SUPPORT_TICKET_SATISFACTION";
    private static final String OP_CONSENT_GRANT = "SUPPORT_CONSENT_GRANT";
    private static final String OP_CONSENT_REVOKE = "SUPPORT_CONSENT_REVOKE";
    private static final String OP_INTERVENTION_CREATE = "SUPPORT_INTERVENTION_CREATE";
    private static final String OP_INTERVENTION_COMPLETE = "SUPPORT_INTERVENTION_COMPLETE";
    private static final String OP_INTERVENTION_CANCEL = "SUPPORT_INTERVENTION_CANCEL";
    private static final String OP_ARTICLE_CREATE = "SUPPORT_ARTICLE_CREATE";
    private static final String OP_ARTICLE_PUBLISH = "SUPPORT_ARTICLE_PUBLISH";
    private static final String OP_ARTICLE_WITHDRAW = "SUPPORT_ARTICLE_WITHDRAW";

    private static final String REF_TICKET = "support-ticket:";
    private static final String REF_CONSENT = "support-consent:";
    private static final String REF_INTERVENTION = "support-intervention:";
    private static final String REF_ARTICLE = "support-article:";

    private static final int MAX_EVENTS = 500;
    private static final int MAX_RELATED = 100;
    private static final int HISTORY_LIMIT = 20;

    private final SupportStore store;
    private final RemoteSupportService remoteSupport;
    private final CustomerService customers;
    private final InstanceService instances;
    private final StepUpService stepUp;
    private final OperationService operations;
    private final AuditService audit;
    private final ObjectMapper json;

    public SupportService(
            SupportStore store,
            RemoteSupportService remoteSupport,
            CustomerService customers,
            InstanceService instances,
            StepUpService stepUp,
            OperationService operations,
            AuditService audit,
            ObjectMapper json) {
        this.store = store;
        this.remoteSupport = remoteSupport;
        this.customers = customers;
        this.instances = instances;
        this.stepUp = stepUp;
        this.operations = operations;
        this.audit = audit;
        this.json = json;
    }

    // ---- Tickets ----

    public TicketsPage tickets(
            String rawStatus,
            String rawPriority,
            UUID customerId,
            UUID instanceId,
            UUID assignedTo,
            String rawCursor,
            int limit) {
        String status = normalizeChoice(rawStatus, SupportCodes.STATUSES, "Unknown ticket status");
        String priority = normalizeChoice(rawPriority, SupportCodes.PRIORITIES, "Unknown ticket priority");
        return pageTickets(status, priority, customerId, instanceId, assignedTo, false, rawCursor, limit);
    }

    public TicketsPage incidents(String rawCursor, int limit) {
        return pageTickets(null, null, null, null, null, true, rawCursor, limit);
    }

    private TicketsPage pageTickets(
            String status,
            String priority,
            UUID customerId,
            UUID instanceId,
            UUID assignedTo,
            boolean openIncidentsOnly,
            String rawCursor,
            int limit) {
        CursorKey cursor = parseCursor(rawCursor);
        int bounded = Math.max(1, Math.min(limit, 100));
        List<TicketRow> rows = store.listTickets(
                status, priority, customerId, instanceId, assignedTo, openIncidentsOnly,
                cursor == null ? null : cursor.at(), cursor == null ? null : cursor.id(), bounded + 1);
        boolean hasMore = rows.size() > bounded;
        List<TicketRow> page = hasMore ? rows.subList(0, bounded) : rows;
        Instant now = now();
        String next = hasMore
                ? formatCursor(page.get(page.size() - 1).createdAt(), page.get(page.size() - 1).id())
                : null;
        return new TicketsPage(page.stream().map(row -> toTicketView(row, now)).toList(), next);
    }

    public TicketDetail ticket(UUID id) {
        TicketRow ticket = requireTicket(id);
        return detailOf(ticket, now());
    }

    @Transactional
    public TicketDetail createTicket(
            OperatorPrincipal principal,
            UUID customerId,
            UUID instanceId,
            String rawSubject,
            String rawDescription,
            String rawCategory,
            String rawPriority,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_TICKET_CREATE, REF_TICKET);
        if (replay.isPresent()) {
            return detailOf(requireTicket(replay.get()), now());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        customers.require(customerId);
        if (instanceId != null) {
            requireCustomerInstance(instanceId, customerId, "Instance does not belong to customer");
        }
        String subject = requireText(rawSubject, 3, 160, "subject");
        String description = requireText(rawDescription, 10, 4000, "description");
        String category = requireChoice(rawCategory, SupportCodes.CATEGORIES, "Unknown ticket category");
        String priority = requireChoice(rawPriority, SupportCodes.PRIORITIES, "Unknown ticket priority");
        Instant now = now();
        String number = store.nextTicketNumber(now.atZone(ZoneOffset.UTC).getYear());
        SupportCodes.SlaDue due = SupportCodes.slaDue(priority, now);
        TicketWrite write = new TicketWrite(
                UUID.randomUUID(), number, customerId, instanceId, subject, description, category, priority,
                due.responseDueAt(), due.resolutionDueAt(), now, principal.operatorId());
        store.insertTicket(write);
        appendEvent(write.id(), "CREATED", principal.operatorId(), null, Map.of("priority", priority, "category", category), now);
        TicketRow created = requireTicket(write.id());
        var operation = operations.record(
                OP_TICKET_CREATE, "SUPPORT_TICKET", created.id().toString(), principal.operatorId(), reason, "L1", key,
                REF_TICKET + created.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "SUPPORT_TICKET_CREATED", "SUPPORT_TICKET",
                created.id().toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "number", created.number(),
                        "priority", created.priority(),
                        "category", created.category()));
        return detailOf(created, now);
    }

    @Transactional
    public TicketDetail assignTicket(
            OperatorPrincipal principal, UUID ticketId, UUID assigneeId, String rawReason,
            String stepUpCode, String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_TICKET_ASSIGN, REF_TICKET);
        if (replay.isPresent()) {
            return detailOf(requireTicket(replay.get()), now());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        TicketRow ticket = requireTicket(ticketId);
        if ("CLOSED".equals(ticket.status())) {
            throw conflict("Ticket is closed");
        }
        if (!store.activeOperatorExists(assigneeId)) {
            throw invalid("Assignee not found or inactive");
        }
        if (assigneeId.equals(ticket.assignedTo())) {
            throw conflict("Ticket is already assigned to this operator");
        }
        Instant now = now();
        if (store.assignTicket(ticket.id(), assigneeId, now) != 1) {
            throw conflict("Ticket is closed");
        }
        Map<String, String> metadata = new LinkedHashMap<>();
        if (ticket.assignedTo() != null) {
            metadata.put("previousAssigneeId", ticket.assignedTo().toString());
        }
        metadata.put("assigneeId", assigneeId.toString());
        appendEvent(ticket.id(), "ASSIGNED", principal.operatorId(), null, metadata, now);
        TicketRow updated = requireTicket(ticket.id());
        var operation = operations.record(
                OP_TICKET_ASSIGN, "SUPPORT_TICKET", updated.id().toString(), principal.operatorId(), reason, "L2", key,
                REF_TICKET + updated.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "SUPPORT_TICKET_ASSIGNED", "SUPPORT_TICKET",
                updated.id().toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "number", updated.number(),
                        "assigneeId", assigneeId.toString()));
        return detailOf(updated, now);
    }

    @Transactional
    public TicketDetail changePriority(
            OperatorPrincipal principal, UUID ticketId, String rawPriority, String rawReason,
            String stepUpCode, String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_TICKET_PRIORITY, REF_TICKET);
        if (replay.isPresent()) {
            return detailOf(requireTicket(replay.get()), now());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        String priority = requireChoice(rawPriority, SupportCodes.PRIORITIES, "Unknown ticket priority");
        TicketRow ticket = requireTicket(ticketId);
        if ("CLOSED".equals(ticket.status())) {
            throw conflict("Ticket is closed");
        }
        if (priority.equals(ticket.priority())) {
            throw conflict("Ticket already has this priority");
        }
        Instant now = now();
        SupportCodes.SlaDue due = SupportCodes.slaDue(priority, ticket.createdAt());
        if (store.changePriority(ticket.id(), priority, due.responseDueAt(), due.resolutionDueAt(), now) != 1) {
            throw conflict("Ticket is closed");
        }
        appendEvent(
                ticket.id(), "PRIORITY_CHANGED", principal.operatorId(), null,
                Map.of("from", ticket.priority(), "to", priority), now);
        TicketRow updated = requireTicket(ticket.id());
        var operation = operations.record(
                OP_TICKET_PRIORITY, "SUPPORT_TICKET", updated.id().toString(), principal.operatorId(), reason, "L2", key,
                REF_TICKET + updated.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "SUPPORT_TICKET_PRIORITY_CHANGED", "SUPPORT_TICKET",
                updated.id().toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "number", updated.number(),
                        "from", ticket.priority(),
                        "to", priority));
        return detailOf(updated, now);
    }

    @Transactional
    public TicketDetail addComment(
            OperatorPrincipal principal,
            UUID ticketId,
            String rawBody,
            Boolean customerVisible,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_TICKET_COMMENT, REF_TICKET);
        if (replay.isPresent()) {
            return detailOf(requireTicket(replay.get()), now());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        String body = requireText(rawBody, 1, 4000, "body");
        boolean visible = Boolean.TRUE.equals(customerVisible);
        TicketRow ticket = requireTicket(ticketId);
        if ("CLOSED".equals(ticket.status())) {
            throw conflict("Ticket is closed");
        }
        Instant now = now();
        appendEvent(
                ticket.id(), "COMMENT", principal.operatorId(), body,
                Map.of("customerVisible", Boolean.toString(visible)), now);
        if (ticket.firstResponseAt() == null) {
            store.recordFirstResponse(ticket.id(), now);
            appendEvent(ticket.id(), "FIRST_RESPONSE", principal.operatorId(), null, Map.of("via", "COMMENT"), now);
        } else {
            store.touchTicket(ticket.id(), now);
        }
        TicketRow updated = requireTicket(ticket.id());
        var operation = operations.record(
                OP_TICKET_COMMENT, "SUPPORT_TICKET", updated.id().toString(), principal.operatorId(), reason, "L1", key,
                REF_TICKET + updated.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "SUPPORT_TICKET_COMMENTED", "SUPPORT_TICKET",
                updated.id().toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "number", updated.number(),
                        "customerVisible", Boolean.toString(visible)));
        return detailOf(updated, now);
    }

    @Transactional
    public TicketDetail changeStatus(
            OperatorPrincipal principal,
            UUID ticketId,
            String rawStatus,
            String rawResolutionSummary,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_TICKET_STATUS, REF_TICKET);
        if (replay.isPresent()) {
            return detailOf(requireTicket(replay.get()), now());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        String target = requireChoice(rawStatus, SupportCodes.STATUSES, "Unknown ticket status");
        TicketRow ticket = requireTicket(ticketId);
        if ("CLOSED".equals(ticket.status())) {
            throw conflict("Ticket is closed");
        }
        if (target.equals(ticket.status())) {
            throw conflict("Ticket already has this status");
        }
        if (!SupportCodes.canTransition(ticket.status(), target)) {
            throw conflict("Invalid status transition from " + ticket.status() + " to " + target);
        }
        String resolutionSummary = null;
        Instant resolvedAt = null;
        Instant closedAt = null;
        if ("RESOLVED".equals(target)) {
            resolutionSummary = requireText(rawResolutionSummary, 8, 1000, "resolutionSummary");
            resolvedAt = now();
        } else if ("CLOSED".equals(target)) {
            closedAt = now();
        }
        Instant now = now();
        if (store.transitionTicket(ticket.id(), ticket.status(), target, now, resolvedAt, resolutionSummary, closedAt) != 1) {
            throw conflict("Ticket status changed concurrently");
        }
        if (!"IN_PROGRESS".equals(target) && ticket.firstResponseAt() == null) {
            store.recordFirstResponse(ticket.id(), now);
            appendEvent(ticket.id(), "FIRST_RESPONSE", principal.operatorId(), null, Map.of("via", target), now);
        }
        appendEvent(
                ticket.id(), "STATUS_CHANGED", principal.operatorId(), null,
                Map.of("from", ticket.status(), "to", target), now);
        TicketRow updated = requireTicket(ticket.id());
        var operation = operations.record(
                OP_TICKET_STATUS, "SUPPORT_TICKET", updated.id().toString(), principal.operatorId(), reason, "L2", key,
                REF_TICKET + updated.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "SUPPORT_TICKET_STATUS_CHANGED", "SUPPORT_TICKET",
                updated.id().toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "number", updated.number(),
                        "from", ticket.status(),
                        "to", target));
        return detailOf(updated, now);
    }

    @Transactional
    public TicketDetail recordSatisfaction(
            OperatorPrincipal principal,
            UUID ticketId,
            Integer score,
            String rawComment,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_TICKET_SATISFACTION, REF_TICKET);
        if (replay.isPresent()) {
            return detailOf(requireTicket(replay.get()), now());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        if (!SupportCodes.isValidScore(score)) {
            throw invalid("score must be between 1 and 5");
        }
        String comment = trimToNull(rawComment);
        if (comment != null && comment.length() > 1000) {
            throw invalid("comment must contain 1000 characters max");
        }
        TicketRow ticket = requireTicket(ticketId);
        if (!"RESOLVED".equals(ticket.status()) && !"CLOSED".equals(ticket.status())) {
            throw conflict("Satisfaction can only be recorded for a resolved or closed ticket");
        }
        if (ticket.satisfactionScore() != null) {
            throw conflict("Satisfaction already recorded");
        }
        Instant now = now();
        if (store.recordSatisfaction(ticket.id(), score, comment, now) != 1) {
            throw conflict("Satisfaction already recorded");
        }
        appendEvent(
                ticket.id(), "SATISFACTION_RECORDED", principal.operatorId(), comment,
                Map.of("score", Integer.toString(score)), now);
        TicketRow updated = requireTicket(ticket.id());
        var operation = operations.record(
                OP_TICKET_SATISFACTION, "SUPPORT_TICKET", updated.id().toString(), principal.operatorId(), reason, "L1",
                key, REF_TICKET + updated.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "SUPPORT_TICKET_SATISFACTION_RECORDED", "SUPPORT_TICKET",
                updated.id().toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "number", updated.number(),
                        "score", Integer.toString(score)));
        return detailOf(updated, now);
    }

    // ---- Diagnostic sous consentement ----

    @Transactional
    public ConsentView grantConsent(
            OperatorPrincipal principal,
            UUID ticketId,
            UUID instanceId,
            String rawScope,
            String rawValidUntil,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_CONSENT_GRANT, REF_CONSENT);
        if (replay.isPresent()) {
            return toConsentView(requireConsent(replay.get()), now());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        String scope = requireChoice(rawScope, SupportCodes.CONSENT_SCOPES, "Unknown consent scope");
        TicketRow ticket = requireTicket(ticketId);
        if ("CLOSED".equals(ticket.status())) {
            throw conflict("Ticket is closed");
        }
        requireCustomerInstance(instanceId, ticket.customerId(), "Instance does not belong to ticket customer");
        Instant now = now();
        Instant validUntil = parseInstant(rawValidUntil, "validUntil");
        if (!SupportCodes.isValidConsentWindow(now, validUntil)) {
            throw invalid("validUntil must be in the future and within 7 days");
        }
        if (store.activeConsentExists(ticket.id(), instanceId)) {
            throw conflict("An active consent already exists for this ticket and instance");
        }
        ConsentWrite write = new ConsentWrite(
                UUID.randomUUID(), ticket.id(), ticket.customerId(), instanceId, scope, reason, now, validUntil, now,
                principal.operatorId());
        store.insertConsent(write);
        appendEvent(
                ticket.id(), "DIAGNOSTIC_CONSENT_GRANTED", principal.operatorId(), null,
                Map.of(
                        "consentId", write.id().toString(),
                        "instanceId", instanceId.toString(),
                        "scope", scope,
                        "validUntil", validUntil.toString()),
                now);
        store.touchTicket(ticket.id(), now);
        ConsentRow created = requireConsent(write.id());
        var operation = operations.record(
                OP_CONSENT_GRANT, "SUPPORT_CONSENT", created.id().toString(), principal.operatorId(), reason, "L2", key,
                REF_CONSENT + created.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "SUPPORT_DIAGNOSTIC_CONSENT_GRANTED", "SUPPORT_CONSENT",
                created.id().toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "ticket", ticket.number(),
                        "instanceId", instanceId.toString(),
                        "scope", scope,
                        "validUntil", validUntil.toString()));
        return toConsentView(created, now);
    }

    @Transactional
    public ConsentView revokeConsent(
            OperatorPrincipal principal, UUID consentId, String rawReason, String stepUpCode, String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_CONSENT_REVOKE, REF_CONSENT);
        if (replay.isPresent()) {
            return toConsentView(requireConsent(replay.get()), now());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        ConsentRow consent = requireConsent(consentId);
        if (!"ACTIVE".equals(consent.status())) {
            throw conflict("Consent is already revoked");
        }
        Instant now = now();
        if (store.revokeConsent(consent.id(), now, reason) != 1) {
            throw conflict("Consent is already revoked");
        }
        appendEvent(
                consent.ticketId(), "DIAGNOSTIC_CONSENT_REVOKED", principal.operatorId(), null,
                Map.of("consentId", consent.id().toString(), "instanceId", consent.instanceId().toString()), now);
        remoteSupport.revokeForConsent(consent.id(), principal.operatorId(), now, "Consent revoked");
        store.touchTicket(consent.ticketId(), now);
        ConsentRow revoked = requireConsent(consent.id());
        var operation = operations.record(
                OP_CONSENT_REVOKE, "SUPPORT_CONSENT", revoked.id().toString(), principal.operatorId(), reason, "L2", key,
                REF_CONSENT + revoked.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "SUPPORT_DIAGNOSTIC_CONSENT_REVOKED", "SUPPORT_CONSENT",
                revoked.id().toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "instanceId", revoked.instanceId().toString()));
        return toConsentView(revoked, now);
    }

    public DiagnosticsView diagnostics(OperatorPrincipal principal, UUID ticketId) {
        OperatorGuard.requireRead(principal);
        TicketRow ticket = requireTicket(ticketId);
        Instant now = now();
        List<ConsentRow> active = store.listActiveConsents(ticket.id(), now);
        List<DiagnosticsConsentView> consents = new ArrayList<>();
        for (ConsentRow consent : active) {
            boolean telemetry = "TELEMETRY".equals(consent.scope()) || "ALL".equals(consent.scope());
            boolean registry = "REGISTRY".equals(consent.scope()) || "ALL".equals(consent.scope());
            List<TelemetryView> telemetryViews = telemetry
                    ? store.telemetryByInstance(consent.instanceId()).stream().map(this::toTelemetryView).toList()
                    : List.of();
            List<RegistrySnapshotView> registryViews = registry
                    ? store.registryByInstance(consent.instanceId()).stream()
                            .map(SupportService::toRegistryView)
                            .toList()
                    : List.of();
            consents.add(new DiagnosticsConsentView(
                    consent.id(), consent.instanceId(), consent.instanceName(), consent.scope(),
                    consent.validFrom(), consent.validUntil(), telemetryViews, registryViews));
        }
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "SUPPORT_DIAGNOSTIC_VIEWED", "SUPPORT_TICKET",
                ticket.id().toString(),
                Map.of("number", ticket.number(), "activeConsents", Integer.toString(consents.size())));
        return new DiagnosticsView(ticket.id(), now, consents);
    }

    // ---- Interventions ----

    @Transactional
    public InterventionView createIntervention(
            OperatorPrincipal principal,
            UUID ticketId,
            String rawKind,
            UUID instanceId,
            String rawSummary,
            String rawStartedAt,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_INTERVENTION_CREATE, REF_INTERVENTION);
        if (replay.isPresent()) {
            return toInterventionView(requireIntervention(replay.get()));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        String kind = requireChoice(rawKind, SupportCodes.INTERVENTION_KINDS, "Unknown intervention kind");
        TicketRow ticket = requireTicket(ticketId);
        if ("CLOSED".equals(ticket.status())) {
            throw conflict("Ticket is closed");
        }
        if (instanceId != null) {
            requireCustomerInstance(instanceId, ticket.customerId(), "Instance does not belong to ticket customer");
        }
        String summary = requireText(rawSummary, 8, 500, "summary");
        Instant now = now();
        Instant startedAt = rawStartedAt == null || rawStartedAt.isBlank() ? now : parseInstant(rawStartedAt, "startedAt");
        if (startedAt.isAfter(now)) {
            throw invalid("startedAt must not be in the future");
        }
        InterventionWrite write = new InterventionWrite(
                UUID.randomUUID(), ticket.id(), instanceId, kind, summary, startedAt, now, principal.operatorId());
        store.insertIntervention(write);
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("interventionId", write.id().toString());
        metadata.put("kind", kind);
        if (instanceId != null) {
            metadata.put("instanceId", instanceId.toString());
        }
        appendEvent(ticket.id(), "INTERVENTION_CREATED", principal.operatorId(), null, metadata, now);
        store.touchTicket(ticket.id(), now);
        InterventionRow created = requireIntervention(write.id());
        var operation = operations.record(
                OP_INTERVENTION_CREATE, "SUPPORT_INTERVENTION", created.id().toString(), principal.operatorId(), reason,
                "L1", key, REF_INTERVENTION + created.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "SUPPORT_INTERVENTION_CREATED", "SUPPORT_INTERVENTION",
                created.id().toString(),
                Map.of("operationId", operation.id().toString(), "ticket", ticket.number(), "kind", kind));
        return toInterventionView(created);
    }

    @Transactional
    public InterventionView completeIntervention(
            OperatorPrincipal principal,
            UUID interventionId,
            String rawReport,
            String rawEndedAt,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_INTERVENTION_COMPLETE, REF_INTERVENTION);
        if (replay.isPresent()) {
            return toInterventionView(requireIntervention(replay.get()));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        String report = requireText(rawReport, 8, 2000, "report");
        InterventionRow intervention = requireIntervention(interventionId);
        if (!"PLANNED".equals(intervention.status())) {
            throw conflict("Intervention is not planned");
        }
        Instant now = now();
        Instant endedAt = rawEndedAt == null || rawEndedAt.isBlank() ? now : parseInstant(rawEndedAt, "endedAt");
        if (endedAt.isBefore(intervention.startedAt())) {
            throw invalid("endedAt must not be before startedAt");
        }
        if (endedAt.isAfter(now)) {
            throw invalid("endedAt must not be in the future");
        }
        if (store.completeIntervention(intervention.id(), report, endedAt, now, principal.operatorId()) != 1) {
            throw conflict("Intervention is not planned");
        }
        appendEvent(
                intervention.ticketId(), "INTERVENTION_COMPLETED", principal.operatorId(), null,
                Map.of("interventionId", intervention.id().toString(), "kind", intervention.kind()), now);
        store.touchTicket(intervention.ticketId(), now);
        InterventionRow completed = requireIntervention(intervention.id());
        var operation = operations.record(
                OP_INTERVENTION_COMPLETE, "SUPPORT_INTERVENTION", completed.id().toString(), principal.operatorId(),
                reason, "L2", key, REF_INTERVENTION + completed.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "SUPPORT_INTERVENTION_COMPLETED", "SUPPORT_INTERVENTION",
                completed.id().toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "ticket", completed.ticketNumber(),
                        "kind", completed.kind()));
        return toInterventionView(completed);
    }

    @Transactional
    public InterventionView cancelIntervention(
            OperatorPrincipal principal, UUID interventionId, String rawReason, String stepUpCode, String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_INTERVENTION_CANCEL, REF_INTERVENTION);
        if (replay.isPresent()) {
            return toInterventionView(requireIntervention(replay.get()));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        InterventionRow intervention = requireIntervention(interventionId);
        if (!"PLANNED".equals(intervention.status())) {
            throw conflict("Intervention is not planned");
        }
        Instant now = now();
        if (store.cancelIntervention(intervention.id(), now, reason) != 1) {
            throw conflict("Intervention is not planned");
        }
        appendEvent(
                intervention.ticketId(), "INTERVENTION_CANCELLED", principal.operatorId(), null,
                Map.of("interventionId", intervention.id().toString(), "kind", intervention.kind()), now);
        store.touchTicket(intervention.ticketId(), now);
        InterventionRow cancelled = requireIntervention(intervention.id());
        var operation = operations.record(
                OP_INTERVENTION_CANCEL, "SUPPORT_INTERVENTION", cancelled.id().toString(), principal.operatorId(),
                reason, "L2", key, REF_INTERVENTION + cancelled.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "SUPPORT_INTERVENTION_CANCELLED", "SUPPORT_INTERVENTION",
                cancelled.id().toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "ticket", cancelled.ticketNumber(),
                        "kind", cancelled.kind()));
        return toInterventionView(cancelled);
    }

    // ---- Base de connaissance ----

    public ArticlesPage articles(String rawAudience, String rawStatus, String rawCursor, int limit) {
        String audience = normalizeChoice(rawAudience, SupportCodes.ARTICLE_AUDIENCES, "Unknown article audience");
        String status = normalizeChoice(rawStatus, SupportCodes.ARTICLE_STATUSES, "Unknown article status");
        CursorKey cursor = parseCursor(rawCursor);
        int bounded = Math.max(1, Math.min(limit, 100));
        List<ArticleRow> rows = store.listArticles(
                audience, status, cursor == null ? null : cursor.at(), cursor == null ? null : cursor.id(), bounded + 1);
        boolean hasMore = rows.size() > bounded;
        List<ArticleRow> page = hasMore ? rows.subList(0, bounded) : rows;
        String next = hasMore
                ? formatCursor(page.get(page.size() - 1).createdAt(), page.get(page.size() - 1).id())
                : null;
        return new ArticlesPage(page.stream().map(SupportService::toArticleView).toList(), next);
    }

    @Transactional
    public ArticleView createArticle(
            OperatorPrincipal principal,
            String rawSlug,
            String rawTitle,
            String rawBody,
            String rawAudience,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_ARTICLE_CREATE, REF_ARTICLE);
        if (replay.isPresent()) {
            return toArticleView(requireArticle(replay.get()));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        String slug = rawSlug == null ? "" : rawSlug.trim().toLowerCase(Locale.ROOT);
        if (!SupportCodes.isValidSlug(slug)) {
            throw invalid("slug must match [a-z][a-z0-9-]{1,59}");
        }
        String title = requireText(rawTitle, 3, 160, "title");
        String body = requireText(rawBody, 8, 10000, "body");
        String audience = requireChoice(rawAudience, SupportCodes.ARTICLE_AUDIENCES, "Unknown article audience");
        if (store.articleSlugExists(slug)) {
            throw conflict("Article slug already exists");
        }
        Instant now = now();
        ArticleWrite write = new ArticleWrite(
                UUID.randomUUID(), slug, title, body, audience, now, principal.operatorId());
        store.insertArticle(write);
        ArticleRow created = requireArticle(write.id());
        var operation = operations.record(
                OP_ARTICLE_CREATE, "SUPPORT_ARTICLE", created.id().toString(), principal.operatorId(), reason, "L1", key,
                REF_ARTICLE + created.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "SUPPORT_ARTICLE_CREATED", "SUPPORT_ARTICLE",
                created.id().toString(),
                Map.of("operationId", operation.id().toString(), "slug", created.slug(), "audience", audience));
        return toArticleView(created);
    }

    @Transactional
    public ArticleView publishArticle(
            OperatorPrincipal principal, UUID articleId, String rawReason, String stepUpCode, String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_ARTICLE_PUBLISH, REF_ARTICLE);
        if (replay.isPresent()) {
            return toArticleView(requireArticle(replay.get()));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        ArticleRow article = requireArticle(articleId);
        if (!"DRAFT".equals(article.status())) {
            throw conflict("Article is not a draft");
        }
        Instant now = now();
        if (store.publishArticle(article.id(), now) != 1) {
            throw conflict("Article is not a draft");
        }
        ArticleRow published = requireArticle(article.id());
        var operation = operations.record(
                OP_ARTICLE_PUBLISH, "SUPPORT_ARTICLE", published.id().toString(), principal.operatorId(), reason, "L2",
                key, REF_ARTICLE + published.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "SUPPORT_ARTICLE_PUBLISHED", "SUPPORT_ARTICLE",
                published.id().toString(),
                Map.of("operationId", operation.id().toString(), "slug", published.slug()));
        return toArticleView(published);
    }

    @Transactional
    public ArticleView withdrawArticle(
            OperatorPrincipal principal, UUID articleId, String rawReason, String stepUpCode, String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_ARTICLE_WITHDRAW, REF_ARTICLE);
        if (replay.isPresent()) {
            return toArticleView(requireArticle(replay.get()));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        ArticleRow article = requireArticle(articleId);
        if (!"PUBLISHED".equals(article.status())) {
            throw conflict("Article is not published");
        }
        Instant now = now();
        if (store.withdrawArticle(article.id(), now, reason) != 1) {
            throw conflict("Article is not published");
        }
        ArticleRow withdrawn = requireArticle(article.id());
        var operation = operations.record(
                OP_ARTICLE_WITHDRAW, "SUPPORT_ARTICLE", withdrawn.id().toString(), principal.operatorId(), reason, "L2",
                key, REF_ARTICLE + withdrawn.id());
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "SUPPORT_ARTICLE_WITHDRAWN", "SUPPORT_ARTICLE",
                withdrawn.id().toString(),
                Map.of("operationId", operation.id().toString(), "slug", withdrawn.slug()));
        return toArticleView(withdrawn);
    }

    // ---- Historique client et tableau de bord ----

    public CustomerHistoryView customerHistory(UUID customerId) {
        PlatformCustomer customer = customers.require(customerId);
        Instant now = now();
        List<TicketView> recentTickets = store.listTickets(
                        null, null, customer.id(), null, null, false, null, null, HISTORY_LIMIT).stream()
                .map(row -> toTicketView(row, now))
                .toList();
        List<InterventionView> recentInterventions = store.listInterventionsByCustomer(customer.id(), HISTORY_LIMIT)
                .stream()
                .map(SupportService::toInterventionView)
                .toList();
        List<ArticleView> publishedArticles =
                store.listArticles("CUSTOMER", "PUBLISHED", null, null, HISTORY_LIMIT).stream()
                        .map(SupportService::toArticleView)
                        .toList();
        return new CustomerHistoryView(
                new CustomerSummary(customer.id(), customer.name(), customer.status()),
                now,
                store.countTicketsByCustomer(customer.id()),
                store.countOpenTicketsByCustomer(customer.id()),
                store.countOpenIncidentsByCustomer(customer.id()),
                store.countActiveConsentsByCustomer(customer.id(), now),
                new SatisfactionSummary(
                        store.countSatisfactionByCustomer(customer.id()),
                        store.averageSatisfactionByCustomer(customer.id())),
                recentTickets,
                recentInterventions,
                publishedArticles);
    }

    public OverviewView overview() {
        Instant now = now();
        Map<String, Integer> byStatus = withDefaults(store.countTicketsByStatus(), SupportCodes.STATUSES);
        Map<String, Integer> byPriority = withDefaults(store.countTicketsByPriority(), SupportCodes.PRIORITIES);
        Map<String, Integer> byCategory = withDefaults(store.countTicketsByCategory(), SupportCodes.CATEGORIES);
        long total = byStatus.values().stream().mapToLong(Integer::longValue).sum();
        TicketsSummary tickets = new TicketsSummary(
                total,
                store.countOpenTickets(),
                store.countUnassignedOpen(),
                store.countOpenIncidents(),
                store.countResolvedSince(now.minus(Duration.ofDays(30))),
                byStatus,
                byPriority,
                byCategory);
        SlaSummary sla = new SlaSummary(
                store.countBreached(now),
                store.countResponseBreached(now),
                store.countResolutionBreached(now),
                store.averageFirstResponseSeconds(),
                store.averageResolutionSeconds());
        SatisfactionSummary satisfaction = new SatisfactionSummary(
                store.countSatisfactionResponses(), store.averageSatisfactionScore());
        DiagnosticsSummary diagnostics = new DiagnosticsSummary(store.countActiveConsents(now), store.countTotalConsents());
        Map<String, Integer> interventionsByStatus =
                withDefaults(store.countInterventionsByStatus(), SupportCodes.INTERVENTION_STATUSES);
        InterventionsSummary interventions = new InterventionsSummary(
                interventionsByStatus.values().stream().mapToLong(Integer::longValue).sum(), interventionsByStatus);
        Map<String, Integer> articlesByStatus = withDefaults(store.countArticlesByStatus(), SupportCodes.ARTICLE_STATUSES);
        ArticlesSummary articles = new ArticlesSummary(
                articlesByStatus.values().stream().mapToLong(Integer::longValue).sum(), articlesByStatus);
        YearMonth current = YearMonth.now(ZoneOffset.UTC);
        Instant since = current.minusMonths(5).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        Map<String, Integer> created = store.countMonthlyCreated(since);
        Map<String, Integer> resolved = store.countMonthlyResolved(since);
        Map<String, Integer> closed = store.countMonthlyClosed(since);
        List<MonthlyPoint> monthly = new ArrayList<>();
        for (int i = 5; i >= 0; i--) {
            String month = current.minusMonths(i).toString();
            monthly.add(new MonthlyPoint(
                    month,
                    created.getOrDefault(month, 0),
                    resolved.getOrDefault(month, 0),
                    closed.getOrDefault(month, 0)));
        }
        return new OverviewView(now, tickets, sla, satisfaction, diagnostics, interventions, articles, monthly);
    }

    // ---- Chargement, événements et mapping ----

    private TicketRow requireTicket(UUID id) {
        return store.findTicketById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Ticket not found"));
    }

    private ConsentRow requireConsent(UUID id) {
        return store.findConsentById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Consent not found"));
    }

    private InterventionRow requireIntervention(UUID id) {
        return store.findInterventionById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Intervention not found"));
    }

    private ArticleRow requireArticle(UUID id) {
        return store.findArticleById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Article not found"));
    }

    private ManagedInstance requireCustomerInstance(UUID instanceId, UUID customerId, String message) {
        ManagedInstance instance = instances.require(instanceId);
        if (!instance.customerId().equals(customerId)) {
            throw invalid(message);
        }
        return instance;
    }

    private void appendEvent(
            UUID ticketId, String type, UUID actorId, String body, Map<String, String> metadata, Instant at) {
        String metadataJson = json.writeValueAsString(metadata == null ? Map.of() : metadata);
        store.insertEvent(new EventWrite(
                UUID.randomUUID(), ticketId, type, actorId == null ? "SYSTEM" : "OPERATOR", actorId, body, metadataJson, at));
    }

    private TicketDetail detailOf(TicketRow ticket, Instant now) {
        List<EventView> events = store.listEvents(ticket.id(), MAX_EVENTS).stream()
                .map(this::toEventView)
                .toList();
        List<ConsentView> consents = store.listConsents(ticket.id(), MAX_RELATED).stream()
                .map(row -> toConsentView(row, now))
                .toList();
        List<InterventionView> interventions = store.listInterventionsByTicket(ticket.id(), MAX_RELATED).stream()
                .map(SupportService::toInterventionView)
                .toList();
        return new TicketDetail(toTicketView(ticket, now), events, consents, interventions);
    }

    private TicketView toTicketView(TicketRow t, Instant now) {
        String responseState = SupportCodes.responseState(t.firstResponseAt(), t.slaResponseDueAt(), now);
        String resolutionState = SupportCodes.resolutionState(t.resolvedAt(), t.slaResolutionDueAt(), now);
        String slaState = SupportCodes.overallSlaState(t.status(), responseState, resolutionState);
        return new TicketView(
                t.id(), t.number(), t.customerId(), t.customerName(), t.instanceId(), t.instanceName(), t.subject(),
                t.description(), t.category(), t.priority(), t.status(), t.assignedTo(), t.assignedToName(),
                t.slaResponseDueAt(), t.slaResolutionDueAt(), t.firstResponseAt(), t.resolvedAt(), t.closedAt(),
                t.resolutionSummary(), t.satisfactionScore(), t.satisfactionComment(), t.satisfactionAt(),
                t.createdAt(), t.createdBy(), t.updatedAt(), responseState, resolutionState, slaState);
    }

    private EventView toEventView(EventRow e) {
        JsonNode metadata = e.metadata() == null ? null : json.readTree(e.metadata());
        return new EventView(e.id(), e.eventType(), e.actorType(), e.actorId(), e.body(), metadata, e.occurredAt());
    }

    private static ConsentView toConsentView(ConsentRow c, Instant now) {
        boolean active = "ACTIVE".equals(c.status()) && !now.isBefore(c.validFrom()) && now.isBefore(c.validUntil());
        return new ConsentView(
                c.id(), c.ticketId(), c.customerId(), c.instanceId(), c.instanceName(), c.scope(), c.reason(),
                c.validFrom(), c.validUntil(), c.status(), active, c.grantedAt(), c.grantedBy(), c.revokedAt(),
                c.revokedReason());
    }

    private static InterventionView toInterventionView(InterventionRow v) {
        return new InterventionView(
                v.id(), v.ticketId(), v.ticketNumber(), v.instanceId(), v.instanceName(), v.kind(), v.summary(),
                v.report(), v.status(), v.startedAt(), v.endedAt(), v.createdAt(), v.createdBy(), v.completedAt(),
                v.completedBy(), v.cancelledAt(), v.cancelledReason());
    }

    private static ArticleView toArticleView(ArticleRow a) {
        return new ArticleView(
                a.id(), a.slug(), a.title(), a.body(), a.audience(), a.status(), a.createdAt(), a.createdBy(),
                a.publishedAt(), a.withdrawnAt(), a.withdrawnReason());
    }

    private TelemetryView toTelemetryView(TelemetryRow row) {
        return new TelemetryView(
                row.installationId(), row.appVersion(), row.health(),
                row.components() == null ? null : json.readTree(row.components()),
                row.metrics() == null ? null : json.readTree(row.metrics()),
                row.collectedAt(), row.receivedAt(), row.clockSkewMs());
    }

    private static RegistrySnapshotView toRegistryView(RegistrySnapshot snapshot) {
        return new RegistrySnapshotView(
                snapshot.installationId(),
                snapshot.collectedAt(),
                snapshot.receivedAt(),
                snapshot.components().stream().map(c -> new ComponentView(c.key(), c.version())).toList());
    }

    // ---- Validation et idempotence ----

    private static String normalizeChoice(String raw, List<String> allowed, String message) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(value)) {
            throw invalid(message);
        }
        return value;
    }

    private static String requireChoice(String raw, List<String> allowed, String message) {
        String value = normalizeChoice(raw, allowed, message);
        if (value == null) {
            throw invalid(message);
        }
        return value;
    }

    private static String requireText(String raw, int min, int max, String label) {
        String value = raw == null ? "" : raw.trim();
        if (value.length() < min || value.length() > max) {
            throw invalid(label + " must contain " + min + " to " + max + " characters");
        }
        return value;
    }

    private static String requireReason(String raw) {
        return requireText(raw, 8, 500, "reason");
    }

    private static Instant parseInstant(String raw, String label) {
        if (raw == null || raw.isBlank()) {
            throw invalid(label + " must be an ISO-8601 instant");
        }
        try {
            return Instant.parse(raw.trim());
        } catch (RuntimeException e) {
            throw invalid(label + " must be an ISO-8601 instant");
        }
    }

    private static String trimToNull(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String requireIdempotencyKey(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.IDEMPOTENCY_REQUIRED", "Idempotency-Key header is required");
        }
        String key = raw.trim();
        if (key.length() > 200) {
            throw invalid("Idempotency-Key is too long");
        }
        return key;
    }

    private Optional<UUID> replayId(String key, String expectedType, String refPrefix) {
        var existing = operations.findByIdempotencyKey(key);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        if (!expectedType.equals(existing.get().operationType())) {
            throw conflict("Idempotency key already used for another operation");
        }
        String reference = existing.get().resultReference();
        if (reference == null || !reference.startsWith(refPrefix)) {
            throw conflict("Idempotent operation result is unavailable");
        }
        try {
            return Optional.of(UUID.fromString(reference.substring(refPrefix.length())));
        } catch (IllegalArgumentException e) {
            throw conflict("Idempotent operation result is unavailable");
        }
    }

    private static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", detail);
    }

    private static ApiException conflict(String detail) {
        return new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", detail);
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    private static Map<String, Integer> withDefaults(Map<String, Integer> counts, List<String> keys) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String key : keys) {
            out.put(key, counts.getOrDefault(key, 0));
        }
        return out;
    }

    // ---- Curseur composite ----

    private static String formatCursor(Instant at, UUID id) {
        return at + "|" + id;
    }

    private static CursorKey parseCursor(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String cursor = raw.trim();
        int sep = cursor.lastIndexOf('|');
        if (sep <= 0 || sep == cursor.length() - 1) {
            throw invalid("Invalid cursor");
        }
        try {
            return new CursorKey(Instant.parse(cursor.substring(0, sep)), UUID.fromString(cursor.substring(sep + 1)));
        } catch (RuntimeException e) {
            throw invalid("Invalid cursor");
        }
    }

    private record CursorKey(Instant at, UUID id) {}

    // ---- Contrats de vue ----

    public record TicketsPage(List<TicketView> items, String nextCursor) {}

    public record ArticlesPage(List<ArticleView> items, String nextCursor) {}

    public record TicketView(
            UUID id,
            String number,
            UUID customerId,
            String customerName,
            UUID instanceId,
            String instanceName,
            String subject,
            String description,
            String category,
            String priority,
            String status,
            UUID assignedTo,
            String assignedToName,
            Instant slaResponseDueAt,
            Instant slaResolutionDueAt,
            Instant firstResponseAt,
            Instant resolvedAt,
            Instant closedAt,
            String resolutionSummary,
            Integer satisfactionScore,
            String satisfactionComment,
            Instant satisfactionAt,
            Instant createdAt,
            UUID createdBy,
            Instant updatedAt,
            String slaResponseState,
            String slaResolutionState,
            String slaState) {}

    public record EventView(
            UUID id, String eventType, String actorType, UUID actorId, String body, JsonNode metadata, Instant occurredAt) {}

    public record ConsentView(
            UUID id,
            UUID ticketId,
            UUID customerId,
            UUID instanceId,
            String instanceName,
            String scope,
            String reason,
            Instant validFrom,
            Instant validUntil,
            String status,
            boolean active,
            Instant grantedAt,
            UUID grantedBy,
            Instant revokedAt,
            String revokedReason) {}

    public record InterventionView(
            UUID id,
            UUID ticketId,
            String ticketNumber,
            UUID instanceId,
            String instanceName,
            String kind,
            String summary,
            String report,
            String status,
            Instant startedAt,
            Instant endedAt,
            Instant createdAt,
            UUID createdBy,
            Instant completedAt,
            UUID completedBy,
            Instant cancelledAt,
            String cancelledReason) {}

    public record TicketDetail(
            TicketView ticket, List<EventView> events, List<ConsentView> consents, List<InterventionView> interventions) {}

    public record TelemetryView(
            UUID installationId,
            String appVersion,
            String health,
            JsonNode components,
            JsonNode metrics,
            Instant collectedAt,
            Instant receivedAt,
            Long clockSkewMs) {}

    public record ComponentView(String key, String version) {}

    public record RegistrySnapshotView(
            UUID installationId, Instant collectedAt, Instant receivedAt, List<ComponentView> components) {}

    public record DiagnosticsConsentView(
            UUID consentId,
            UUID instanceId,
            String instanceName,
            String scope,
            Instant validFrom,
            Instant validUntil,
            List<TelemetryView> telemetry,
            List<RegistrySnapshotView> registry) {}

    public record DiagnosticsView(UUID ticketId, Instant generatedAt, List<DiagnosticsConsentView> consents) {}

    public record ArticleView(
            UUID id,
            String slug,
            String title,
            String body,
            String audience,
            String status,
            Instant createdAt,
            UUID createdBy,
            Instant publishedAt,
            Instant withdrawnAt,
            String withdrawnReason) {}

    public record CustomerSummary(UUID id, String name, String status) {}

    public record CustomerHistoryView(
            CustomerSummary customer,
            Instant generatedAt,
            long ticketsTotal,
            long openTickets,
            long openIncidents,
            long activeConsents,
            SatisfactionSummary satisfaction,
            List<TicketView> recentTickets,
            List<InterventionView> recentInterventions,
            List<ArticleView> publishedArticles) {}

    public record TicketsSummary(
            long total,
            long open,
            long unassigned,
            long openIncidents,
            long resolvedLast30Days,
            Map<String, Integer> byStatus,
            Map<String, Integer> byPriority,
            Map<String, Integer> byCategory) {}

    public record SlaSummary(
            long breached,
            long responseBreached,
            long resolutionBreached,
            Double averageFirstResponseSeconds,
            Double averageResolutionSeconds) {}

    public record SatisfactionSummary(long responses, Double averageScore) {}

    public record DiagnosticsSummary(long activeConsents, long totalConsents) {}

    public record InterventionsSummary(long total, Map<String, Integer> byStatus) {}

    public record ArticlesSummary(long total, Map<String, Integer> byStatus) {}

    public record MonthlyPoint(String month, long created, long resolved, long closed) {}

    public record OverviewView(
            Instant generatedAt,
            TicketsSummary tickets,
            SlaSummary sla,
            SatisfactionSummary satisfaction,
            DiagnosticsSummary diagnostics,
            InterventionsSummary interventions,
            ArticlesSummary articles,
            List<MonthlyPoint> monthly) {}
}
