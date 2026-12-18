package com.authority.cc.commands.infrastructure.http;

import com.authority.cc.commands.application.CommandService;
import com.authority.cc.commands.application.CommandService.CommandEvent;
import com.authority.cc.commands.domain.Command;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.SessionContext;
import com.authority.cc.identity.application.SessionService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.shared.web.Cursors;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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
@RequestMapping("/control/v1/operator/commands")
public class OperatorCommandController {

    private final CommandService commands;
    private final SessionService sessions;

    public OperatorCommandController(CommandService commands, SessionService sessions) {
        this.commands = commands;
        this.sessions = sessions;
    }

    @PostMapping
    public CommandView issue(
            @Valid @RequestBody IssueCommandRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        Command command = commands.issue(
                principal,
                request.installationId(),
                request.commandType(),
                request.parameters(),
                request.expiresAt(),
                request.reason(),
                stepUpCode,
                idempotencyKey);
        return CommandView.from(command, null);
    }

    @GetMapping
    public Page list(
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) String edition,
            @RequestParam(required = false) UUID instanceId,
            @RequestParam(required = false) UUID installationId,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "25") int limit,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        int bounded = Math.max(1, Math.min(limit, 100));
        List<Command> rows =
                commands.list(Cursors.parse(cursor), bounded + 1, edition, instanceId, installationId, status);
        boolean hasMore = rows.size() > bounded;
        List<Command> page = hasMore ? rows.subList(0, bounded) : rows;
        String next = hasMore ? Cursors.format(page.get(page.size() - 1).issuedAt()) : null;
        return new Page(page.stream().map(c -> CommandView.from(c, null)).toList(), next);
    }

    @GetMapping("/{id}")
    public CommandView get(@PathVariable UUID id, @AuthenticationPrincipal OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        Command command = commands.requireFresh(id);
        List<CommandEventView> events =
                commands.eventsOf(id).stream().map(CommandEventView::from).toList();
        return CommandView.from(command, events);
    }

    @PostMapping("/{id}/cancel")
    public CommandView cancel(
            @PathVariable UUID id,
            @Valid @RequestBody CancelCommandRequest request,
            @RequestHeader(value = "X-Step-Up-Code", required = false) String stepUpCode,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal OperatorPrincipal principal,
            HttpServletRequest http) {
        sessions.requireCsrf(http, SessionContext.require(http));
        Command command = commands.cancel(principal, id, request.reason(), stepUpCode, idempotencyKey);
        return CommandView.from(command, null);
    }

    public record IssueCommandRequest(
            @NotNull UUID installationId,
            @NotBlank @Size(max = 40) String commandType,
            Map<String, Object> parameters,
            Instant expiresAt,
            @NotBlank @Size(min = 8, max = 500) String reason) {}

    public record CancelCommandRequest(@NotBlank @Size(min = 8, max = 500) String reason) {}

    public record Page(List<CommandView> items, String nextCursor) {}

    public record CommandView(
            UUID id,
            UUID operationId,
            UUID installationId,
            UUID instanceId,
            String commandType,
            int schemaVersion,
            String status,
            Instant issuedAt,
            Instant expiresAt,
            String nonce,
            String idempotencyKey,
            Map<String, Object> parameters,
            Map<String, Object> policyContext,
            String keyId,
            String documentHash,
            Map<String, Object> document,
            Instant deliveredAt,
            Instant completedAt,
            Map<String, Object> result,
            UUID createdBy,
            Instant createdAt,
            List<CommandEventView> events) {
        static CommandView from(Command c, List<CommandEventView> events) {
            return new CommandView(
                    c.id(),
                    c.operationId(),
                    c.installationId(),
                    c.instanceId(),
                    c.commandType(),
                    c.schemaVersion(),
                    c.effectiveStatus(Instant.now()),
                    c.issuedAt(),
                    c.expiresAt(),
                    c.nonce(),
                    c.idempotencyKey(),
                    c.parameters(),
                    c.policyContext(),
                    c.keyId(),
                    c.documentHash(),
                    c.document(),
                    c.deliveredAt(),
                    c.completedAt(),
                    c.result(),
                    c.createdBy(),
                    c.createdAt(),
                    events);
        }
    }

    public record CommandEventView(
            long id, String type, String actorId, Instant occurredAt, Map<String, Object> metadata) {
        static CommandEventView from(CommandEvent e) {
            return new CommandEventView(e.id(), e.type(), e.actorId(), e.occurredAt(), e.metadata());
        }
    }
}
