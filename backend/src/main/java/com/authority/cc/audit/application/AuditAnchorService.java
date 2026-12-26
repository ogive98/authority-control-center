package com.authority.cc.audit.application;

import com.authority.cc.audit.domain.AuditAnchor;
import com.authority.cc.audit.infrastructure.persistence.AuditAnchorStore;
import com.authority.cc.audit.infrastructure.persistence.AuditAnchorStore.AnchorRow;
import com.authority.cc.audit.infrastructure.persistence.AuditAnchorStore.AuditHead;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.StepUpService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.licensing.application.SigningKeyService;
import com.authority.cc.licensing.infrastructure.persistence.SigningKeyStore.SigningKeyRecord;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.operations.domain.Operation;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.error.ApiException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Ancrage périodique signé du journal d'audit (L21, CC-ADR-031). */
@Service
public class AuditAnchorService {

    private static final String OPERATION_TYPE = "AUDIT_ANCHOR_SEAL";
    private static final String AUDIT_ACTION = "AUDIT_ANCHOR_SEALED";
    private static final String EXPORT_ACTION = "AUDIT_ANCHORS_EXPORTED";

    private final AuditAnchorStore store;
    private final AuditService audit;
    private final OperationService operations;
    private final StepUpService stepUp;
    private final SigningKeyService signingKeys;
    private final ObjectMapper json;
    private final boolean enabled;
    private final Duration maxAge;
    private final String witnessFile;
    private volatile Instant witnessLastWriteAt;
    private volatile String witnessLastError;

    public AuditAnchorService(
            AuditAnchorStore store,
            AuditService audit,
            OperationService operations,
            StepUpService stepUp,
            SigningKeyService signingKeys,
            ObjectMapper json,
            @Value("${cc.audit-anchor.enabled:true}") boolean enabled,
            @Value("${cc.audit-anchor.max-age:PT2H}") Duration maxAge,
            @Value("${cc.audit-anchor.witness-file:}") String witnessFile) {
        this.store = store;
        this.audit = audit;
        this.operations = operations;
        this.stepUp = stepUp;
        this.signingKeys = signingKeys;
        this.json = json;
        this.enabled = enabled;
        this.maxAge = maxAge;
        this.witnessFile = witnessFile == null ? "" : witnessFile.trim();
    }

    @Transactional(readOnly = true)
    public AnchorsPage page(OperatorPrincipal principal, int limit, Long before) {
        OperatorGuard.requireAuditRead(principal);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        AuditHead head = store.head();
        AnchorRow latest = store.findLatest().orElse(null);
        List<AnchorRow> rows = store.listDesc(limit + 1, before);
        boolean hasMore = rows.size() > limit;
        List<AnchorRow> kept = hasMore ? rows.subList(0, limit) : rows;
        List<AnchorView> items = new ArrayList<>();
        for (AnchorRow row : kept) {
            items.add(toView(row));
        }
        String nextCursor = hasMore ? String.valueOf(kept.get(kept.size() - 1).sequence()) : null;
        String state = latest == null
                ? "NONE"
                : Duration.between(latest.createdAt(), now).compareTo(maxAge) <= 0 ? "FRESH" : "STALE";
        WitnessStatus witness = new WitnessStatus(!witnessFile.isEmpty(), !witnessFile.isEmpty(), witnessLastWriteAt, witnessLastError);
        return new AnchorsPage(
                now,
                state,
                maxAge.toSeconds(),
                store.count(),
                head.sequence(),
                head.hash(),
                witness,
                latest == null ? null : toView(latest),
                items,
                nextCursor);
    }

    @Transactional
    public AnchorView sealManual(
            OperatorPrincipal principal, String reason, String stepUpCode, String idempotencyKey) {
        OperatorGuard.requireAdmin(principal);
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.IDEMPOTENCY_REQUIRED", "Idempotency-Key header is required");
        }
        var existing = operations.findByIdempotencyKey(idempotencyKey.trim());
        if (existing.isPresent()) {
            Operation operation = existing.get();
            if (!OPERATION_TYPE.equals(operation.operationType())) {
                throw new ApiException(
                        HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotency key already used for another operation");
            }
            UUID anchorId = anchorIdFromReference(operation.resultReference());
            if (anchorId == null) {
                throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Replay target is unavailable");
            }
            AnchorRow row = store.findByAnchorId(anchorId)
                    .orElseThrow(() -> new ApiException(
                            HttpStatus.CONFLICT, "CC.CONFLICT", "Replay target is unavailable"));
            return toView(row);
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        UUID anchorId = UUID.randomUUID();
        Operation operation = operations.record(
                OPERATION_TYPE, "AUDIT", "anchor", principal.operatorId(), reason,
                "L2", idempotencyKey.trim(), "audit-anchor:" + anchorId);
        AnchorRow row = createAnchor(anchorId, "MANUAL", principal.operatorId().toString(), reason, operation.id().toString());
        return toView(row);
    }

    /** Scellement planifié : silencieux si aucun événement substantiel n'a été ajouté depuis la dernière ancre. */
    @Transactional
    public void sealScheduled() {
        if (!enabled) {
            return;
        }
        AuditHead head = store.head();
        if (head.sequence() == 0) {
            return;
        }
        AnchorRow latest = store.findLatest().orElse(null);
        if (latest != null && !store.hasSubstantiveEventsAfter(latest.headSequence())) {
            return;
        }
        createAnchor(UUID.randomUUID(), "SCHEDULED", "anchor-scheduler", null, null);
    }

    @Transactional
    public ExportedAnchors exportJsonl(OperatorPrincipal principal) {
        OperatorGuard.requireAuditRead(principal);
        List<AnchorRow> rows = store.listAsc();
        StringBuilder out = new StringBuilder();
        for (AnchorRow row : rows) {
            out.append(json.writeValueAsString(toExportLine(row))).append('\n');
        }
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("rowCount", String.valueOf(rows.size()));
        audit.append(
                "OPERATOR", principal.operatorId().toString(), EXPORT_ACTION, "AUDIT", "anchors", metadata);
        return new ExportedAnchors(out.toString(), rows.size());
    }

    private AnchorRow createAnchor(UUID anchorId, String triggerKind, String actorId, String reason, String operationId) {
        AuditHead head = store.head();
        AnchorRow latest = store.findLatest().orElse(null);
        String prevAnchorHash = latest == null ? AuditAnchor.GENESIS : latest.anchorHash();
        Instant createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        SigningKeyRecord signingKey = signingKeys.current();
        String keyId = signingKey.keyId();
        String canonical = AuditAnchor.canonical(
                prevAnchorHash, anchorId, createdAt, head.sequence(), head.hash(), head.eventCount(), keyId);
        String anchorHash = AuditAnchor.anchorHash(canonical);
        String signature = AuditAnchor.sign(Ed25519Keys.decodePrivateKey(signingKey.privateKey()), canonical);
        AnchorRow row = new AnchorRow(
                0,
                anchorId,
                createdAt,
                head.sequence(),
                head.hash(),
                head.eventCount(),
                prevAnchorHash,
                anchorHash,
                keyId,
                signature,
                triggerKind,
                actorId,
                reason);
        store.insert(row);
        AnchorRow stored = store.findByAnchorId(anchorId)
                .orElseThrow(() -> new IllegalStateException("Stored anchor not found"));
        appendWitness(stored);
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("anchorId", anchorId.toString());
        metadata.put("headSequence", String.valueOf(head.sequence()));
        metadata.put("headHash", head.hash());
        metadata.put("eventCount", String.valueOf(head.eventCount()));
        metadata.put("keyId", keyId);
        metadata.put("anchorHash", anchorHash);
        metadata.put("trigger", triggerKind);
        if (operationId != null) {
            metadata.put("operationId", operationId);
        }
        if ("MANUAL".equals(triggerKind)) {
            audit.append("OPERATOR", actorId, AUDIT_ACTION, "AUDIT", "anchor", metadata);
        } else {
            audit.append("SYSTEM", actorId, AUDIT_ACTION, "AUDIT", "anchor", metadata);
        }
        return stored;
    }

    private void appendWitness(AnchorRow row) {
        if (witnessFile.isEmpty()) {
            return;
        }
        try {
            String line = json.writeValueAsString(toExportLine(row)) + "\n";
            Files.writeString(
                    Path.of(witnessFile),
                    line,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND,
                    StandardOpenOption.WRITE);
            witnessLastWriteAt = Instant.now();
            witnessLastError = null;
        } catch (IOException | RuntimeException e) {
            witnessLastError = "WITNESS_WRITE_FAILED: " + e.getClass().getSimpleName();
        }
    }

    private Map<String, Object> toExportLine(AnchorRow row) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("anchorId", row.anchorId().toString());
        line.put("createdAt", row.createdAt().toString());
        line.put("headSequence", row.headSequence());
        line.put("headHash", row.headHash());
        line.put("eventCount", row.eventCount());
        line.put("prevAnchorHash", row.prevAnchorHash());
        line.put("anchorHash", row.anchorHash());
        line.put("keyId", row.keyId());
        line.put("signature", row.signature());
        line.put("trigger", row.triggerKind());
        line.put("actorId", row.actorId());
        line.put("reason", row.reason());
        return line;
    }

    private AnchorView toView(AnchorRow row) {
        return new AnchorView(
                row.sequence(),
                row.anchorId(),
                row.createdAt(),
                row.headSequence(),
                row.headHash(),
                row.eventCount(),
                row.prevAnchorHash(),
                row.anchorHash(),
                row.keyId(),
                row.signature(),
                row.triggerKind(),
                row.actorId(),
                row.reason());
    }

    private UUID anchorIdFromReference(String reference) {
        if (reference == null || !reference.startsWith("audit-anchor:")) {
            return null;
        }
        try {
            return UUID.fromString(reference.substring("audit-anchor:".length()));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public record AnchorView(
            long sequence,
            UUID anchorId,
            Instant createdAt,
            long headSequence,
            String headHash,
            long eventCount,
            String prevAnchorHash,
            String anchorHash,
            String keyId,
            String signature,
            String trigger,
            String actorId,
            String reason) {}

    public record WitnessStatus(boolean enabled, boolean configured, Instant lastWriteAt, String lastError) {}

    public record AnchorsPage(
            Instant generatedAt,
            String state,
            long maxAgeSeconds,
            long total,
            long headSequence,
            String headHash,
            WitnessStatus witness,
            AnchorView lastAnchor,
            List<AnchorView> items,
            String nextCursor) {}

    public record ExportedAnchors(String jsonl, int rowCount) {}
}
