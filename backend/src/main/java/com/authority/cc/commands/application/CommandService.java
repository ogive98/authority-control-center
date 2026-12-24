package com.authority.cc.commands.application;

import com.authority.cc.commands.domain.Command;
import com.authority.cc.commands.domain.CommandDocuments;
import com.authority.cc.commands.domain.CommandResults;
import com.authority.cc.commands.domain.CommandTypes;
import com.authority.cc.commands.infrastructure.persistence.CommandStore;
import com.authority.cc.commands.infrastructure.persistence.CommandStore.EventRecord;
import com.authority.cc.customers.application.CustomerService;
import com.authority.cc.customers.domain.PlatformCustomer;
import com.authority.cc.editions.domain.EditionCodes;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.StepUpService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.instances.application.InstanceService;
import com.authority.cc.instances.domain.Installation;
import com.authority.cc.instances.domain.ManagedInstance;
import com.authority.cc.licensing.application.SigningKeyService;
import com.authority.cc.licensing.infrastructure.persistence.SigningKeyStore.SigningKeyRecord;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.crypto.CanonicalJson;
import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.crypto.Hashing;
import com.authority.cc.shared.error.ApiException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Service
public class CommandService {

    private static final String OP_ISSUE = "COMMAND_ISSUE";
    private static final String OP_CANCEL = "COMMAND_CANCEL";
    private static final String REF_PREFIX = "command:";
    private static final Set<String> STATUSES =
            Set.of("ISSUED", "DELIVERED", "SUCCEEDED", "FAILED", "EXPIRED", "CANCELLED");
    private static final int MAX_DELIVERED_PER_PULL = 20;
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final CommandStore store;
    private final InstanceService instances;
    private final CustomerService customers;
    private final SigningKeyService signingKeys;
    private final StepUpService stepUp;
    private final OperationService operations;
    private final AuditService audit;
    private final ObjectMapper json;
    private final Duration defaultTtl;
    private final Duration maxTtl;

    public CommandService(
            CommandStore store,
            InstanceService instances,
            CustomerService customers,
            SigningKeyService signingKeys,
            StepUpService stepUp,
            OperationService operations,
            AuditService audit,
            ObjectMapper json,
            @Value("${cc.agent.command-default-ttl:PT10M}") Duration defaultTtl,
            @Value("${cc.agent.command-max-ttl:PT1H}") Duration maxTtl) {
        this.store = store;
        this.instances = instances;
        this.customers = customers;
        this.signingKeys = signingKeys;
        this.stepUp = stepUp;
        this.operations = operations;
        this.audit = audit;
        this.json = json;
        this.defaultTtl = defaultTtl;
        this.maxTtl = maxTtl;
    }

    @Transactional(noRollbackFor = ApiException.class)
    public Command issue(
            OperatorPrincipal principal,
            UUID installationId,
            String rawType,
            Map<String, Object> rawParameters,
            Instant expiresAt,
            String reason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<Command> replay = replay(key, OP_ISSUE);
        if (replay.isPresent()) {
            return replay.get();
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        if (installationId == null) {
            throw validation("installationId is required");
        }
        String commandType;
        Map<String, Object> parameters;
        try {
            commandType = CommandTypes.requireAllowed(rawType);
            parameters = CommandTypes.normalizeParameters(commandType, rawParameters);
        } catch (IllegalArgumentException e) {
            throw validation(e.getMessage());
        }
        Instant now = now();
        Instant expires = expiresAt == null ? now.plus(defaultTtl) : expiresAt.truncatedTo(ChronoUnit.MICROS);
        if (!expires.isAfter(now)) {
            throw validation("expiresAt must be in the future");
        }
        if (expires.isAfter(now.plus(maxTtl))) {
            throw validation("expiresAt exceeds the maximum command lifetime");
        }
        Installation installation = instances
                .findInstallation(installationId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Installation not found"));
        if (!"ACTIVE".equals(installation.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Installation is not active");
        }
        ManagedInstance instance = instances.require(installation.instanceId());
        if (!"ACTIVE".equals(instance.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Instance is not active");
        }
        PlatformCustomer customer = customers.require(instance.customerId());
        if (!"ACTIVE".equals(customer.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Customer is not active");
        }
        String trimmedReason = reason.trim();
        UUID commandId = UUID.randomUUID();
        var operation = operations.record(
                OP_ISSUE,
                "COMMAND",
                commandId.toString(),
                principal.operatorId(),
                trimmedReason,
                "L2",
                key,
                REF_PREFIX + commandId);
        Map<String, Object> policyContext = new LinkedHashMap<>();
        policyContext.put("riskLevel", "L2");
        policyContext.put("issuedBy", principal.operatorId().toString());
        policyContext.put("reason", trimmedReason);
        String nonce = Hashing.randomToken(16);
        Map<String, Object> payload = CommandDocuments.payload(
                commandId,
                operation.id(),
                installationId,
                instance.id(),
                commandType,
                CommandTypes.SCHEMA_VERSION,
                now,
                expires,
                nonce,
                key,
                parameters,
                policyContext);
        SigningKeyRecord signingKey = signingKeys.current();
        CommandDocuments.Signed signed =
                CommandDocuments.sign(payload, signingKey.keyId(), Ed25519Keys.decodePrivateKey(signingKey.privateKey()));
        Command command = new Command(
                commandId,
                operation.id(),
                installationId,
                instance.id(),
                commandType,
                CommandTypes.SCHEMA_VERSION,
                now,
                expires,
                nonce,
                key,
                parameters,
                policyContext,
                signingKey.keyId(),
                signed.document(),
                signed.documentHash(),
                "ISSUED",
                null,
                null,
                null,
                principal.operatorId(),
                now);
        store.insert(command, CanonicalJson.of(signed.document()), CanonicalJson.of(parameters), CanonicalJson.of(policyContext));
        store.insertEvent(commandId, "ISSUED", principal.operatorId().toString(), now, "{}");
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("operationId", operation.id().toString());
        metadata.put("installationId", installationId.toString());
        metadata.put("instanceId", instance.id().toString());
        metadata.put("commandType", commandType);
        metadata.put("expiresAt", expires.toString());
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "COMMAND_ISSUED",
                "COMMAND",
                commandId.toString(),
                metadata);
        return command;
    }

    @Transactional
    public Command cancel(
            OperatorPrincipal principal, UUID commandId, String reason, String stepUpCode, String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<Command> replay = replay(key, OP_CANCEL);
        if (replay.isPresent()) {
            return replay.get();
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        Instant now = now();
        expireStale(now);
        Command command = require(commandId);
        if ("CANCELLED".equals(command.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Command is already cancelled");
        }
        if (!"ISSUED".equals(command.status())) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Command cannot be cancelled once delivered or completed");
        }
        if (store.cancel(commandId, now) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Command cannot be cancelled");
        }
        store.insertEvent(commandId, "CANCELLED", principal.operatorId().toString(), now, "{}");
        var operation = operations.record(
                OP_CANCEL,
                "COMMAND",
                commandId.toString(),
                principal.operatorId(),
                reason.trim(),
                "L2",
                key,
                REF_PREFIX + commandId);
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("operationId", operation.id().toString());
        metadata.put("installationId", command.installationId().toString());
        metadata.put("instanceId", command.instanceId().toString());
        metadata.put("commandType", command.commandType());
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "COMMAND_CANCELLED",
                "COMMAND",
                commandId.toString(),
                metadata);
        return require(commandId);
    }

    public List<Command> list(
            Instant before, int limit, String editionCode, UUID instanceId, UUID installationId, String rawStatus) {
        Instant now = now();
        expireStale(now);
        String normalizedEdition = editionCode == null || editionCode.isBlank() ? null : EditionCodes.normalize(editionCode);
        String status = rawStatus == null || rawStatus.isBlank() ? null : rawStatus.trim().toUpperCase(Locale.ROOT);
        if (status != null && !STATUSES.contains(status)) {
            throw validation("Unknown command status");
        }
        return store.list(before, limit, normalizedEdition, instanceId, installationId, status);
    }

    public Command require(UUID id) {
        return store.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Command not found"));
    }

    @Transactional
    public Command requireFresh(UUID id) {
        expireStale(now());
        return require(id);
    }

    public List<CommandEvent> eventsOf(UUID commandId) {
        return store.listEvents(commandId).stream().map(CommandService::toEvent).toList();
    }

    @Transactional
    public List<Command> pull(Installation installation) {
        Instant now = now();
        expireStale(now);
        List<Command> candidates = store.findDeliverable(installation.id(), now, MAX_DELIVERED_PER_PULL);
        List<Command> delivered = new ArrayList<>();
        for (Command candidate : candidates) {
            if ("ISSUED".equals(candidate.status()) && store.markDelivered(candidate.id(), now) == 1) {
                store.insertEvent(candidate.id(), "DELIVERED", installation.id().toString(), now, "{}");
            }
            delivered.add(require(candidate.id()));
        }
        if (!delivered.isEmpty()) {
            audit.append(
                    "AGENT",
                    installation.id().toString(),
                    "COMMANDS_PULLED",
                    "INSTALLATION",
                    installation.id().toString(),
                    Map.of("count", Integer.toString(delivered.size())));
        }
        return delivered;
    }

    @Transactional(noRollbackFor = ApiException.class)
    public ResultOutcome submitResult(Installation installation, UUID commandId, byte[] rawBody) {
        Map<String, Object> raw;
        try {
            raw = json.readValue(rawBody == null ? new byte[0] : rawBody, MAP_TYPE);
        } catch (Exception e) {
            throw validation("Malformed result body");
        }
        Map<String, Object> normalized;
        try {
            normalized = CommandResults.normalize(raw);
        } catch (IllegalArgumentException e) {
            throw validation(e.getMessage());
        }
        String resultStatus = (String) normalized.get("status");
        Instant now = now();
        Command command = store.findById(commandId)
                .filter(c -> c.installationId().equals(installation.id()))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Command not found"));
        expireOneIfStale(command, now);
        command = require(commandId);
        if (CommandResults.SUCCEEDED.equals(command.status()) || CommandResults.FAILED.equals(command.status())) {
            if (sameResult(command.result(), normalized)) {
                return new ResultOutcome(command, true);
            }
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Command already completed with a different result");
        }
        switch (command.status()) {
            case "EXPIRED" -> throw new ApiException(HttpStatus.CONFLICT, "CC.COMMAND_EXPIRED", "Command has expired");
            case "CANCELLED" -> throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Command was cancelled");
            case "ISSUED" -> throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Command was not delivered");
            case "DELIVERED" -> {
                // état attendu
            }
            default -> throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Command state does not accept a result");
        }
        if (store.complete(commandId, installation.id(), resultStatus, now, CanonicalJson.of(normalized)) != 1) {
            Command fresh = require(commandId);
            if ((CommandResults.SUCCEEDED.equals(fresh.status()) || CommandResults.FAILED.equals(fresh.status()))
                    && sameResult(fresh.result(), normalized)) {
                return new ResultOutcome(fresh, true);
            }
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Command state changed concurrently");
        }
        store.insertEvent(commandId, resultStatus, installation.id().toString(), now, "{}");
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("instanceId", command.instanceId().toString());
        metadata.put("commandType", command.commandType());
        metadata.put("resultStatus", resultStatus);
        audit.append(
                "AGENT",
                installation.id().toString(),
                CommandResults.SUCCEEDED.equals(resultStatus) ? "COMMAND_SUCCEEDED" : "COMMAND_FAILED",
                "COMMAND",
                commandId.toString(),
                metadata);
        return new ResultOutcome(require(commandId), false);
    }

    private static boolean sameResult(Map<String, Object> stored, Map<String, Object> incoming) {
        if (stored == null) {
            return false;
        }
        return CanonicalJson.of(stored).equals(CanonicalJson.of(incoming));
    }

    private void expireStale(Instant now) {
        for (UUID id : store.findStale(now)) {
            if (store.markExpired(id, now) == 1) {
                store.insertEvent(id, "EXPIRED", "system", now, "{}");
                audit.append(
                        "SYSTEM",
                        "system",
                        "COMMAND_EXPIRED",
                        "COMMAND",
                        id.toString(),
                        Map.of("expiredAt", now.toString()));
            }
        }
    }

    private void expireOneIfStale(Command command, Instant now) {
        boolean open = "ISSUED".equals(command.status()) || "DELIVERED".equals(command.status());
        if (open && !command.expiresAt().isAfter(now) && store.markExpired(command.id(), now) == 1) {
            store.insertEvent(command.id(), "EXPIRED", "system", now, "{}");
            audit.append(
                    "SYSTEM",
                    "system",
                    "COMMAND_EXPIRED",
                    "COMMAND",
                    command.id().toString(),
                    Map.of("expiredAt", now.toString()));
        }
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    private String requireIdempotencyKey(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.IDEMPOTENCY_REQUIRED", "Idempotency-Key header is required");
        }
        String key = raw.trim();
        if (key.length() > 200) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Idempotency-Key is too long");
        }
        return key;
    }

    private Optional<Command> replay(String key, String expectedType) {
        var existing = operations.findByIdempotencyKey(key);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        if (!expectedType.equals(existing.get().operationType())) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotency key already used for another operation");
        }
        String reference = existing.get().resultReference();
        if (reference == null || !reference.startsWith(REF_PREFIX)) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotent operation result is unavailable");
        }
        return Optional.of(require(UUID.fromString(reference.substring(REF_PREFIX.length()))));
    }

    private static ApiException validation(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", detail);
    }

    private static CommandEvent toEvent(EventRecord e) {
        return new CommandEvent(e.id(), e.type(), e.actorId(), e.occurredAt(), e.metadata());
    }

    public record ResultOutcome(Command command, boolean replayed) {}

    public record CommandEvent(
            long id, String type, String actorId, Instant occurredAt, Map<String, Object> metadata) {}
}
