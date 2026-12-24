package com.authority.cc.support.application;

import com.authority.cc.commands.application.CommandService;
import com.authority.cc.commands.domain.Command;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.StepUpService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.instances.application.InstanceService;
import com.authority.cc.instances.domain.Installation;
import com.authority.cc.instances.domain.ManagedInstance;
import com.authority.cc.licensing.application.LicenseService;
import com.authority.cc.licensing.domain.License;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.error.ApiException;
import com.authority.cc.support.domain.SupportCodes;
import com.authority.cc.support.infrastructure.persistence.RemoteSupportStore;
import com.authority.cc.support.infrastructure.persistence.RemoteSupportStore.ActionRow;
import com.authority.cc.support.infrastructure.persistence.RemoteSupportStore.ActionWrite;
import com.authority.cc.support.infrastructure.persistence.RemoteSupportStore.SessionRow;
import com.authority.cc.support.infrastructure.persistence.RemoteSupportStore.SessionWrite;
import com.authority.cc.support.infrastructure.persistence.RemoteSupportStore.SubscriptionRef;
import com.authority.cc.support.infrastructure.persistence.SupportStore;
import com.authority.cc.support.infrastructure.persistence.SupportStore.ConsentRow;
import com.authority.cc.support.infrastructure.persistence.SupportStore.EventWrite;
import com.authority.cc.support.infrastructure.persistence.SupportStore.RegistrySnapshot;
import com.authority.cc.support.infrastructure.persistence.SupportStore.TelemetryRow;
import com.authority.cc.support.infrastructure.persistence.SupportStore.TicketRow;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Console de support distante par abonnement sous consentement audité (CC-ADR-025).
 * Aucun shell distant : lectures des données déjà reçues et demandes de commandes allowlistées signées.
 */
@Service
public class RemoteSupportService {

    private static final String OP_SESSION_OPEN = "SUPPORT_REMOTE_SESSION_OPEN";
    private static final String OP_SESSION_END = "SUPPORT_REMOTE_SESSION_END";
    private static final String OP_SESSION_REVOKE = "SUPPORT_REMOTE_SESSION_REVOKE";
    private static final String OP_REMOTE_COMMAND = "SUPPORT_REMOTE_COMMAND";

    private static final String REF_SESSION = "support-remote-session:";
    private static final String REF_ACTION = "support-remote-action:";

    private static final int MAX_SESSIONS = 50;
    private static final int MAX_ACTIONS = 200;
    private static final int MAX_COMMANDS = 50;

    private final RemoteSupportStore store;
    private final SupportStore supportStore;
    private final InstanceService instances;
    private final LicenseService licenses;
    private final CommandService commands;
    private final StepUpService stepUp;
    private final OperationService operations;
    private final AuditService audit;
    private final ObjectMapper json;
    private final Duration sessionTtl;
    private final Duration sessionMaxTtl;

    public RemoteSupportService(
            RemoteSupportStore store,
            SupportStore supportStore,
            InstanceService instances,
            LicenseService licenses,
            CommandService commands,
            StepUpService stepUp,
            OperationService operations,
            AuditService audit,
            ObjectMapper json,
            @Value("${cc.support.remote-session-ttl:PT4H}") Duration sessionTtl,
            @Value("${cc.support.remote-session-max-ttl:PT8H}") Duration sessionMaxTtl) {
        this.store = store;
        this.supportStore = supportStore;
        this.instances = instances;
        this.licenses = licenses;
        this.commands = commands;
        this.stepUp = stepUp;
        this.operations = operations;
        this.audit = audit;
        this.json = json;
        this.sessionTtl = sessionTtl;
        this.sessionMaxTtl = sessionMaxTtl;
    }

    // ---- Sessions ----

    @Transactional(noRollbackFor = ApiException.class)
    public SessionDetail openSession(
            OperatorPrincipal principal,
            UUID ticketId,
            UUID consentId,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_SESSION_OPEN, REF_SESSION);
        if (replay.isPresent()) {
            return detailOf(requireSession(replay.get()), now());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        TicketRow ticket = requireTicket(ticketId);
        if ("CLOSED".equals(ticket.status())) {
            throw conflict("Ticket is closed");
        }
        ConsentRow consent = requireConsent(consentId);
        if (!consent.ticketId().equals(ticket.id())) {
            throw invalid("Consent does not belong to ticket");
        }
        if (ticket.instanceId() != null && !ticket.instanceId().equals(consent.instanceId())) {
            throw invalid("Consent instance does not match ticket instance");
        }
        Instant now = now();
        if (!consentActive(consent, now)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "CC.REMOTE_CONSENT_REQUIRED",
                    "An active ALL-scope diagnostic consent is required");
        }
        requireCustomerInstance(consent.instanceId(), ticket.customerId());
        SubscriptionRef subscription = store.activeSubscription(ticket.customerId(), LocalDate.now(ZoneOffset.UTC))
                .orElseThrow(() -> new ApiException(
                        HttpStatus.CONFLICT,
                        "CC.REMOTE_SUBSCRIPTION_REQUIRED",
                        "An active subscription is required for remote support"));
        expireStale(ticket.id(), now);
        if (store.findActiveSession(ticket.id(), consent.instanceId(), now).isPresent()) {
            throw conflict("An active remote session already exists for this ticket");
        }
        Duration ttl = sessionTtl.compareTo(sessionMaxTtl) > 0 ? sessionMaxTtl : sessionTtl;
        Instant expiresAt = now.plus(ttl);
        if (expiresAt.isAfter(consent.validUntil())) {
            expiresAt = consent.validUntil();
        }
        UUID sessionId = UUID.randomUUID();
        store.insertSession(new SessionWrite(
                sessionId,
                ticket.id(),
                ticket.customerId(),
                consent.instanceId(),
                subscription.id(),
                consent.id(),
                reason,
                now,
                principal.operatorId(),
                expiresAt));
        Map<String, String> eventMeta = new LinkedHashMap<>();
        eventMeta.put("sessionId", sessionId.toString());
        eventMeta.put("instanceId", consent.instanceId().toString());
        eventMeta.put("consentId", consent.id().toString());
        eventMeta.put("subscriptionId", subscription.id().toString());
        eventMeta.put("expiresAt", expiresAt.toString());
        appendEvent(ticket.id(), "REMOTE_SESSION_OPENED", "OPERATOR", principal.operatorId(), null, eventMeta, now);
        supportStore.touchTicket(ticket.id(), now);
        var operation = operations.record(
                OP_SESSION_OPEN,
                "SUPPORT_REMOTE_SESSION",
                sessionId.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_SESSION + sessionId);
        Map<String, String> auditMeta = new LinkedHashMap<>();
        auditMeta.put("operationId", operation.id().toString());
        auditMeta.put("ticket", ticket.number());
        auditMeta.put("instanceId", consent.instanceId().toString());
        auditMeta.put("consentId", consent.id().toString());
        auditMeta.put("subscriptionId", subscription.id().toString());
        auditMeta.put("planCode", subscription.planCode());
        auditMeta.put("expiresAt", expiresAt.toString());
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "SUPPORT_REMOTE_SESSION_OPENED",
                "SUPPORT_REMOTE_SESSION",
                sessionId.toString(),
                auditMeta);
        return detailOf(requireSession(sessionId), now);
    }

    @Transactional
    public SessionList listSessions(OperatorPrincipal principal, UUID ticketId) {
        OperatorGuard.requireRead(principal);
        TicketRow ticket = requireTicket(ticketId);
        Instant now = now();
        expireStale(ticket.id(), now);
        List<SessionView> items = store.listSessionsByTicket(ticket.id(), MAX_SESSIONS).stream()
                .map(row -> toSessionView(row, now))
                .toList();
        return new SessionList(items);
    }

    @Transactional
    public SessionDetail session(OperatorPrincipal principal, UUID sessionId) {
        OperatorGuard.requireRead(principal);
        SessionRow initial = requireSession(sessionId);
        Instant now = now();
        expireStale(initial.ticketId(), now);
        return detailOf(requireSession(sessionId), now);
    }

    @Transactional
    public SessionDetail endSession(
            OperatorPrincipal principal,
            UUID sessionId,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_SESSION_END, REF_SESSION);
        if (replay.isPresent()) {
            return detailOf(requireSession(replay.get()), now());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        SessionRow session = requireSession(sessionId);
        Instant now = now();
        expireStale(session.ticketId(), now);
        session = requireSession(sessionId);
        if (!"ACTIVE".equals(session.status())) {
            throw conflict("Remote session is not active");
        }
        if (store.closeSession(session.id(), "ENDED", now, principal.operatorId(), reason) != 1) {
            throw conflict("Remote session is not active");
        }
        appendEvent(
                session.ticketId(), "REMOTE_SESSION_ENDED", "OPERATOR", principal.operatorId(), null,
                Map.of("sessionId", session.id().toString(), "reason", reason), now);
        supportStore.touchTicket(session.ticketId(), now);
        var operation = operations.record(
                OP_SESSION_END,
                "SUPPORT_REMOTE_SESSION",
                session.id().toString(),
                principal.operatorId(),
                reason,
                "L1",
                key,
                REF_SESSION + session.id());
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "SUPPORT_REMOTE_SESSION_ENDED",
                "SUPPORT_REMOTE_SESSION",
                session.id().toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "ticket", session.ticketNumber(),
                        "instanceId", session.instanceId().toString()));
        return detailOf(requireSession(session.id()), now);
    }

    @Transactional
    public SessionDetail revokeSession(
            OperatorPrincipal principal,
            UUID sessionId,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_SESSION_REVOKE, REF_SESSION);
        if (replay.isPresent()) {
            return detailOf(requireSession(replay.get()), now());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        SessionRow session = requireSession(sessionId);
        Instant now = now();
        expireStale(session.ticketId(), now);
        session = requireSession(sessionId);
        if (!"ACTIVE".equals(session.status())) {
            throw conflict("Remote session is not active");
        }
        if (store.closeSession(session.id(), "REVOKED", now, principal.operatorId(), reason) != 1) {
            throw conflict("Remote session is not active");
        }
        appendEvent(
                session.ticketId(), "REMOTE_SESSION_REVOKED", "OPERATOR", principal.operatorId(), null,
                Map.of("sessionId", session.id().toString(), "reason", reason), now);
        supportStore.touchTicket(session.ticketId(), now);
        var operation = operations.record(
                OP_SESSION_REVOKE,
                "SUPPORT_REMOTE_SESSION",
                session.id().toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_SESSION + session.id());
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "SUPPORT_REMOTE_SESSION_REVOKED",
                "SUPPORT_REMOTE_SESSION",
                session.id().toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "ticket", session.ticketNumber(),
                        "instanceId", session.instanceId().toString()));
        return detailOf(requireSession(session.id()), now);
    }

    /** Appelé par la révocation du consentement : ferme immédiatement les sessions actives liées. */
    public void revokeForConsent(UUID consentId, UUID actorId, Instant at, String reason) {
        for (SessionRow session : store.activeSessionsByConsent(consentId)) {
            if (store.closeSession(session.id(), "REVOKED", at, actorId, reason) != 1) {
                continue;
            }
            appendEvent(
                    session.ticketId(), "REMOTE_SESSION_REVOKED", "OPERATOR", actorId, null,
                    Map.of(
                            "sessionId", session.id().toString(),
                            "consentId", consentId.toString(),
                            "trigger", "CONSENT_REVOKED"),
                    at);
            audit.append(
                    "OPERATOR",
                    actorId.toString(),
                    "SUPPORT_REMOTE_SESSION_REVOKED",
                    "SUPPORT_REMOTE_SESSION",
                    session.id().toString(),
                    Map.of(
                            "ticket", session.ticketNumber(),
                            "consentId", consentId.toString(),
                            "trigger", "CONSENT_REVOKED"));
        }
    }

    // ---- Vues distantes ----

    @Transactional(noRollbackFor = ApiException.class)
    public RemoteView view(OperatorPrincipal principal, UUID sessionId, String rawKind) {
        OperatorGuard.requireRead(principal);
        String kind = normalizeChoice(rawKind, SupportCodes.REMOTE_VIEW_KINDS, "Unknown remote view kind");
        if (kind == null) {
            throw invalid("Unknown remote view kind");
        }
        SessionRow initial = requireSession(sessionId);
        Instant now = now();
        String actionType = "VIEW_" + kind;
        SessionRow session = requireActiveSession(principal, initial, actionType, "{}", now);
        Object data = switch (kind) {
            case "TELEMETRY" -> supportStore.telemetryByInstance(session.instanceId()).stream()
                    .map(this::toTelemetryView)
                    .toList();
            case "REGISTRY" -> supportStore.registryByInstance(session.instanceId()).stream()
                    .map(RemoteSupportService::toRegistryView)
                    .toList();
            case "COMMANDS" -> commands
                    .list(null, MAX_COMMANDS, null, session.instanceId(), null, null)
                    .stream()
                    .map(command -> toCommandSummary(command, now))
                    .toList();
            case "LICENSE" -> List.of(licenseView(session.instanceId()));
            default -> throw invalid("Unknown remote view kind");
        };
        UUID actionId = UUID.randomUUID();
        store.insertAction(new ActionWrite(
                actionId, session.id(), actionType, "{}", null, "ALLOWED", null, principal.operatorId(), null, now));
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "SUPPORT_REMOTE_VIEWED",
                "SUPPORT_REMOTE_SESSION",
                session.id().toString(),
                Map.of(
                        "actionId", actionId.toString(),
                        "actionType", actionType,
                        "ticket", session.ticketNumber(),
                        "instanceId", session.instanceId().toString()));
        return new RemoteView(kind, session.id(), session.instanceId(), now, data);
    }

    @Transactional(noRollbackFor = ApiException.class)
    public RemoteCommandView requestCommand(
            OperatorPrincipal principal,
            UUID sessionId,
            UUID installationId,
            String rawCommandType,
            Map<String, Object> parameters,
            Instant expiresAt,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        if (key.length() > 192) {
            throw invalid("Idempotency-Key is too long");
        }
        Optional<UUID> replay = replayId(key, OP_REMOTE_COMMAND, REF_ACTION);
        if (replay.isPresent()) {
            ActionRow action = requireAction(replay.get());
            Command command = commands.requireFresh(action.commandId());
            return toRemoteCommandView(action, command, now());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        if (installationId == null) {
            throw invalid("installationId is required");
        }
        if (rawCommandType == null || rawCommandType.isBlank()) {
            throw invalid("commandType is required");
        }
        SessionRow initial = requireSession(sessionId);
        SessionRow session = requireActiveSession(principal, initial, "REQUEST_COMMAND", "{}", now());
        Installation installation = instances.findInstallation(installationId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Installation not found"));
        if (!installation.instanceId().equals(session.instanceId())) {
            throw invalid("Installation does not belong to remote session instance");
        }
        Command command = commands.issue(
                principal,
                installationId,
                rawCommandType.trim().toUpperCase(Locale.ROOT),
                parameters,
                expiresAt,
                reason,
                stepUpCode,
                key + ":command");
        Instant now = now();
        Map<String, Object> actionParams = new LinkedHashMap<>();
        actionParams.put("commandType", command.commandType());
        actionParams.put("installationId", installationId.toString());
        if (expiresAt != null) {
            actionParams.put("expiresAt", expiresAt.toString());
        }
        UUID actionId = UUID.randomUUID();
        store.insertAction(new ActionWrite(
                actionId,
                session.id(),
                "REQUEST_COMMAND",
                json.writeValueAsString(actionParams),
                command.id(),
                "ALLOWED",
                null,
                principal.operatorId(),
                key,
                now));
        var operation = operations.record(
                OP_REMOTE_COMMAND,
                "SUPPORT_REMOTE_ACTION",
                actionId.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_ACTION + actionId);
        appendEvent(
                session.ticketId(), "REMOTE_COMMAND_REQUESTED", "OPERATOR", principal.operatorId(), null,
                Map.of(
                        "sessionId", session.id().toString(),
                        "actionId", actionId.toString(),
                        "commandId", command.id().toString(),
                        "commandType", command.commandType()),
                now);
        supportStore.touchTicket(session.ticketId(), now);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "SUPPORT_REMOTE_COMMAND_REQUESTED",
                "SUPPORT_REMOTE_SESSION",
                session.id().toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "actionId", actionId.toString(),
                        "commandId", command.id().toString(),
                        "commandType", command.commandType(),
                        "ticket", session.ticketNumber()));
        ActionRow action = store.findActionById(actionId).orElseThrow();
        return toRemoteCommandView(action, command, now);
    }

    // ---- Contrôles d'activité ----

    private SessionRow requireActiveSession(
            OperatorPrincipal principal, SessionRow session, String actionType, String parametersJson, Instant now) {
        if (!"ACTIVE".equals(session.status())) {
            deny(principal, session, actionType, parametersJson, "CC.REMOTE_SESSION_INACTIVE",
                    "Remote session is not active", now);
        }
        if (!now.isBefore(session.expiresAt())) {
            if (store.expireSession(session.id(), now, "Session expired") == 1) {
                appendEvent(
                        session.ticketId(), "REMOTE_SESSION_EXPIRED", "SYSTEM", null, null,
                        Map.of(
                                "sessionId", session.id().toString(),
                                "expiresAt", session.expiresAt().toString()),
                        now);
                audit.append(
                        "SYSTEM",
                        "system",
                        "SUPPORT_REMOTE_SESSION_EXPIRED",
                        "SUPPORT_REMOTE_SESSION",
                        session.id().toString(),
                        Map.of("ticket", session.ticketNumber(), "expiresAt", session.expiresAt().toString()));
            }
            deny(principal, session, actionType, parametersJson, "CC.REMOTE_SESSION_INACTIVE",
                    "Remote session has expired", now);
        }
        Optional<ConsentRow> consent = supportStore.findConsentById(session.consentId());
        if (consent.isEmpty() || !consentActive(consent.get(), now)) {
            if (store.closeSession(session.id(), "REVOKED", now, null, "Consent no longer active") == 1) {
                appendEvent(
                        session.ticketId(), "REMOTE_SESSION_REVOKED", "SYSTEM", null, null,
                        Map.of(
                                "sessionId", session.id().toString(),
                                "consentId", session.consentId().toString(),
                                "trigger", "CONSENT_INACTIVE"),
                        now);
                audit.append(
                        "SYSTEM",
                        "system",
                        "SUPPORT_REMOTE_SESSION_REVOKED",
                        "SUPPORT_REMOTE_SESSION",
                        session.id().toString(),
                        Map.of(
                                "ticket", session.ticketNumber(),
                                "consentId", session.consentId().toString(),
                                "trigger", "CONSENT_INACTIVE"));
            }
            deny(principal, session, actionType, parametersJson, "CC.REMOTE_SESSION_INACTIVE",
                    "Diagnostic consent is no longer active", now);
        }
        if (store.activeSubscription(session.customerId(), LocalDate.now(ZoneOffset.UTC)).isEmpty()) {
            if (store.closeSession(session.id(), "REVOKED", now, null, "Subscription is no longer active") == 1) {
                appendEvent(
                        session.ticketId(), "REMOTE_SESSION_REVOKED", "SYSTEM", null, null,
                        Map.of(
                                "sessionId", session.id().toString(),
                                "trigger", "SUBSCRIPTION_INACTIVE"),
                        now);
                audit.append(
                        "SYSTEM",
                        "system",
                        "SUPPORT_REMOTE_SESSION_REVOKED",
                        "SUPPORT_REMOTE_SESSION",
                        session.id().toString(),
                        Map.of("ticket", session.ticketNumber(), "trigger", "SUBSCRIPTION_INACTIVE"));
            }
            deny(principal, session, actionType, parametersJson, "CC.REMOTE_SUBSCRIPTION_REQUIRED",
                    "Subscription is no longer active", now);
        }
        return session;
    }

    private void deny(
            OperatorPrincipal principal,
            SessionRow session,
            String actionType,
            String parametersJson,
            String denialCode,
            String detail,
            Instant now) {
        UUID actionId = UUID.randomUUID();
        store.insertAction(new ActionWrite(
                actionId, session.id(), actionType, parametersJson, null, "DENIED", denialCode,
                principal.operatorId(), null, now));
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "SUPPORT_REMOTE_DENIED",
                "SUPPORT_REMOTE_SESSION",
                session.id().toString(),
                Map.of(
                        "actionId", actionId.toString(),
                        "actionType", actionType,
                        "denialCode", denialCode,
                        "ticket", session.ticketNumber(),
                        "instanceId", session.instanceId().toString()));
        throw new ApiException(HttpStatus.CONFLICT, denialCode, detail);
    }

    private void expireStale(UUID ticketId, Instant now) {
        for (SessionRow active : store.activeSessionsByTicket(ticketId)) {
            if (!now.isBefore(active.expiresAt())) {
                if (store.expireSession(active.id(), now, "Session expired") == 1) {
                    appendEvent(
                            active.ticketId(), "REMOTE_SESSION_EXPIRED", "SYSTEM", null, null,
                            Map.of(
                                    "sessionId", active.id().toString(),
                                    "expiresAt", active.expiresAt().toString()),
                            now);
                    audit.append(
                            "SYSTEM",
                            "system",
                            "SUPPORT_REMOTE_SESSION_EXPIRED",
                            "SUPPORT_REMOTE_SESSION",
                            active.id().toString(),
                            Map.of("ticket", active.ticketNumber(), "expiresAt", active.expiresAt().toString()));
                }
                continue;
            }
            boolean consentStillActive = supportStore.findConsentById(active.consentId())
                    .map(consent -> consentActive(consent, now))
                    .orElse(false);
            if (!consentStillActive && store.closeSession(active.id(), "REVOKED", now, null, "Consent no longer active") == 1) {
                appendEvent(
                        active.ticketId(), "REMOTE_SESSION_REVOKED", "SYSTEM", null, null,
                        Map.of(
                                "sessionId", active.id().toString(),
                                "consentId", active.consentId().toString(),
                                "trigger", "CONSENT_INACTIVE"),
                        now);
                audit.append(
                        "SYSTEM",
                        "system",
                        "SUPPORT_REMOTE_SESSION_REVOKED",
                        "SUPPORT_REMOTE_SESSION",
                        active.id().toString(),
                        Map.of(
                                "ticket", active.ticketNumber(),
                                "consentId", active.consentId().toString(),
                                "trigger", "CONSENT_INACTIVE"));
            }
        }
    }

    private static boolean consentActive(ConsentRow consent, Instant now) {
        return "ACTIVE".equals(consent.status())
                && "ALL".equals(consent.scope())
                && !now.isBefore(consent.validFrom())
                && now.isBefore(consent.validUntil());
    }

    // ---- Chargement et helpers ----

    private TicketRow requireTicket(UUID id) {
        return supportStore.findTicketById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Ticket not found"));
    }

    private ConsentRow requireConsent(UUID id) {
        return supportStore.findConsentById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Consent not found"));
    }

    private SessionRow requireSession(UUID id) {
        return store.findSessionById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Remote session not found"));
    }

    private ActionRow requireAction(UUID id) {
        return store.findActionById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Remote support action not found"));
    }

    private ManagedInstance requireCustomerInstance(UUID instanceId, UUID customerId) {
        ManagedInstance instance = instances.require(instanceId);
        if (!instance.customerId().equals(customerId)) {
            throw invalid("Instance does not belong to ticket customer");
        }
        return instance;
    }

    private void appendEvent(
            UUID ticketId, String type, String actorType, UUID actorId, String body, Map<String, String> metadata, Instant at) {
        String metadataJson = json.writeValueAsString(metadata == null ? Map.of() : metadata);
        supportStore.insertEvent(new EventWrite(
                UUID.randomUUID(), ticketId, type, actorType, actorId, body, metadataJson, at));
    }

    private SessionDetail detailOf(SessionRow session, Instant now) {
        List<ActionView> actions = store.listActions(session.id(), MAX_ACTIONS).stream()
                .map(this::toActionView)
                .toList();
        return new SessionDetail(toSessionView(session, now), actions);
    }

    private static SessionView toSessionView(SessionRow s, Instant now) {
        boolean active = "ACTIVE".equals(s.status()) && now.isBefore(s.expiresAt());
        return new SessionView(
                s.id(), s.ticketId(), s.ticketNumber(), s.customerId(), s.instanceId(), s.instanceName(),
                s.subscriptionId(), s.planCode(), s.planName(), s.consentId(), s.status(), s.reason(),
                s.openedAt(), s.openedBy(), s.expiresAt(), s.endedAt(), s.endedBy(), s.endedReason(), active);
    }

    private ActionView toActionView(ActionRow a) {
        JsonNode parameters = a.parameters() == null ? null : json.readTree(a.parameters());
        return new ActionView(
                a.id(), a.sessionId(), a.actionType(), parameters, a.commandId(), a.outcome(), a.denialCode(),
                a.actorId(), a.occurredAt());
    }

    private RemoteCommandView toRemoteCommandView(ActionRow action, Command command, Instant now) {
        return new RemoteCommandView(
                action.id(), action.sessionId(), command.id(), command.installationId(), command.commandType(),
                command.effectiveStatus(now), command.issuedAt(), command.expiresAt(), command.completedAt(),
                command.result());
    }

    private TelemetryView toTelemetryView(TelemetryRow row) {
        return new TelemetryView(
                row.installationId(), row.appVersion(), row.health(),
                row.components() == null ? null : json.readTree(row.components()),
                row.metrics() == null ? null : json.readTree(row.metrics()),
                row.collectedAt(), row.receivedAt(), row.clockSkewMs());
    }

    private static RegistryView toRegistryView(RegistrySnapshot snapshot) {
        return new RegistryView(
                snapshot.installationId(),
                snapshot.collectedAt(),
                snapshot.receivedAt(),
                snapshot.components().stream().map(c -> new ComponentView(c.key(), c.version())).toList());
    }

    private static CommandSummaryView toCommandSummary(Command c, Instant now) {
        return new CommandSummaryView(
                c.id(), c.installationId(), c.commandType(), c.effectiveStatus(now), c.parameters(),
                c.issuedAt(), c.expiresAt(), c.deliveredAt(), c.completedAt(), c.result(), c.createdBy());
    }

    private LicenseView licenseView(UUID instanceId) {
        Optional<License> latest = licenses.latestForInstance(instanceId);
        if (latest.isEmpty()) {
            return new LicenseView(null, "NONE", null, null, null, null, null, null, null, null, null, false, null, null, null);
        }
        License l = latest.get();
        return new LicenseView(
                l.id(),
                licenses.stateOf(l).name(),
                l.status(),
                l.editionCode(),
                l.plan(),
                l.issuedAt(),
                l.expiresAt(),
                l.graceDays(),
                l.licenseVersion(),
                l.keyId(),
                l.documentHash(),
                l.isRevoked(),
                l.revokedAt(),
                l.revokedReason(),
                l.document());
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

    private static String requireReason(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.length() < 8 || value.length() > 500) {
            throw invalid("reason must contain 8 to 500 characters");
        }
        return value;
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

    // ---- Contrats de vue ----

    public record SessionList(List<SessionView> items) {}

    public record SessionDetail(SessionView session, List<ActionView> actions) {}

    public record SessionView(
            UUID id,
            UUID ticketId,
            String ticketNumber,
            UUID customerId,
            UUID instanceId,
            String instanceName,
            UUID subscriptionId,
            String planCode,
            String planName,
            UUID consentId,
            String status,
            String reason,
            Instant openedAt,
            UUID openedBy,
            Instant expiresAt,
            Instant endedAt,
            UUID endedBy,
            String endedReason,
            boolean active) {}

    public record ActionView(
            UUID id,
            UUID sessionId,
            String actionType,
            JsonNode parameters,
            UUID commandId,
            String outcome,
            String denialCode,
            UUID actorId,
            Instant occurredAt) {}

    public record RemoteView(String kind, UUID sessionId, UUID instanceId, Instant generatedAt, Object data) {}

    public record RemoteCommandView(
            UUID actionId,
            UUID sessionId,
            UUID commandId,
            UUID installationId,
            String commandType,
            String status,
            Instant issuedAt,
            Instant expiresAt,
            Instant completedAt,
            Map<String, Object> result) {}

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

    public record RegistryView(
            UUID installationId, Instant collectedAt, Instant receivedAt, List<ComponentView> components) {}

    public record CommandSummaryView(
            UUID id,
            UUID installationId,
            String commandType,
            String status,
            Map<String, Object> parameters,
            Instant issuedAt,
            Instant expiresAt,
            Instant deliveredAt,
            Instant completedAt,
            Map<String, Object> result,
            UUID createdBy) {}

    public record LicenseView(
            UUID id,
            String state,
            String status,
            String editionCode,
            String plan,
            Instant issuedAt,
            Instant expiresAt,
            Integer graceDays,
            Integer licenseVersion,
            String keyId,
            String documentHash,
            boolean revoked,
            Instant revokedAt,
            String revokedReason,
            Map<String, Object> document) {}
}
