package com.authority.cc.commands.infrastructure.http;

import com.authority.cc.agent.application.AgentService;
import com.authority.cc.commands.application.CommandService;
import com.authority.cc.commands.application.CommandService.ResultOutcome;
import com.authority.cc.commands.domain.Command;
import com.authority.cc.instances.domain.Installation;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/installations/current/commands")
public class AgentCommandController {

    private final AgentService agent;
    private final CommandService commands;

    public AgentCommandController(AgentService agent, CommandService commands) {
        this.agent = agent;
        this.commands = commands;
    }

    @GetMapping
    public CommandsResponse pull(HttpServletRequest http) {
        Installation installation = agent.authenticate(http, new byte[0]);
        List<DeliveredCommand> list =
                commands.pull(installation).stream().map(DeliveredCommand::from).toList();
        return new CommandsResponse(list);
    }

    @PostMapping("/{commandId}/result")
    public ResultResponse submitResult(
            @PathVariable UUID commandId,
            @RequestBody(required = false) byte[] rawBody,
            HttpServletRequest http) {
        Installation installation = agent.authenticate(http, rawBody);
        ResultOutcome outcome = commands.submitResult(installation, commandId, rawBody);
        return ResultResponse.from(outcome);
    }

    public record DeliveredCommand(
            UUID commandId,
            String commandType,
            Instant issuedAt,
            Instant expiresAt,
            Map<String, Object> document) {
        static DeliveredCommand from(Command c) {
            return new DeliveredCommand(c.id(), c.commandType(), c.issuedAt(), c.expiresAt(), c.document());
        }
    }

    public record CommandsResponse(List<DeliveredCommand> commands) {}

    public record ResultResponse(
            UUID commandId, String status, Instant completedAt, boolean replayed, Map<String, Object> result) {
        static ResultResponse from(ResultOutcome outcome) {
            Command c = outcome.command();
            return new ResultResponse(c.id(), c.status(), c.completedAt(), outcome.replayed(), c.result());
        }
    }
}
