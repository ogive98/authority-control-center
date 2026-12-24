package com.authority.cc.oidc.application;

import com.authority.cc.editions.application.EditionService;
import com.authority.cc.editions.domain.EditionCodes;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.StepUpService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.oidc.domain.OidcRules;
import com.authority.cc.oidc.infrastructure.persistence.OidcStore;
import com.authority.cc.oidc.infrastructure.persistence.OidcStore.OidcClientRow;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.crypto.Hashing;
import com.authority.cc.shared.error.ApiException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Registre opérateur des clients OIDC/OAuth2 (une entrée par édition/produit AUTHORITY). */
@Service
public class OidcClientService {

    private static final String OP_CREATE = "OIDC_CLIENT_CREATE";
    private static final String OP_DISABLE = "OIDC_CLIENT_DISABLE";
    private static final String OP_ENABLE = "OIDC_CLIENT_ENABLE";
    private static final String REF_PREFIX = "oidc-client:";
    private static final Pattern NAME = Pattern.compile("^[^\\r\\n\\t]{2,120}$");

    private final OidcStore store;
    private final EditionService editions;
    private final StepUpService stepUp;
    private final OperationService operations;
    private final AuditService audit;

    public OidcClientService(
            OidcStore store,
            EditionService editions,
            StepUpService stepUp,
            OperationService operations,
            AuditService audit) {
        this.store = store;
        this.editions = editions;
        this.stepUp = stepUp;
        this.operations = operations;
        this.audit = audit;
    }

    public List<OidcClientView> list(OperatorPrincipal principal) {
        OperatorGuard.requireRead(principal);
        return store.listClients().stream().map(OidcClientView::from).toList();
    }

    @Transactional
    public OidcClientCreatedView create(
            OperatorPrincipal principal,
            String rawName,
            String rawClientType,
            String rawEditionCode,
            List<String> rawRedirectUris,
            List<String> rawPostLogoutRedirectUris,
            List<String> rawScopes,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireAdmin(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<OidcClientRow> replay = replay(key, OP_CREATE);
        if (replay.isPresent()) {
            return new OidcClientCreatedView(OidcClientView.from(replay.get()), null);
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        String name = rawName == null ? "" : rawName.trim();
        if (!NAME.matcher(name).matches()) {
            throw invalid("name must contain 2 to 120 characters");
        }
        String clientType;
        List<String> redirectUris;
        List<String> postLogout;
        List<String> scopes;
        try {
            clientType = OidcRules.normalizeClientType(rawClientType);
            redirectUris = OidcRules.validateRedirectUris(rawRedirectUris);
            postLogout = rawPostLogoutRedirectUris == null || rawPostLogoutRedirectUris.isEmpty()
                    ? List.of()
                    : OidcRules.validateRedirectUris(rawPostLogoutRedirectUris);
            scopes = OidcRules.normalizeAllowedScopes(rawScopes);
        } catch (IllegalArgumentException e) {
            throw invalid(e.getMessage());
        }
        String editionCode = null;
        if (rawEditionCode != null && !rawEditionCode.isBlank()) {
            try {
                editionCode = EditionCodes.normalize(rawEditionCode);
            } catch (IllegalArgumentException e) {
                throw invalid("Invalid editionCode");
            }
            editions.requireActive(editionCode);
        }
        Instant now = now();
        UUID id = UUID.randomUUID();
        String clientId = nextClientId(name);
        String clientSecret = "CONFIDENTIAL".equals(clientType) ? Hashing.randomToken(32) : null;
        OidcClientRow row = new OidcClientRow(
                id,
                clientId,
                clientSecret == null ? null : Hashing.sha256Hex(clientSecret),
                name,
                clientType,
                editionCode,
                redirectUris,
                postLogout,
                scopes,
                "ACTIVE",
                now,
                principal.operatorId(),
                now,
                principal.operatorId(),
                null,
                null);
        store.insertClient(row);
        var operation = operations.record(
                OP_CREATE,
                "OIDC_CLIENT",
                id.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_PREFIX + id);
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("operationId", operation.id().toString());
        metadata.put("clientId", clientId);
        metadata.put("clientType", clientType);
        metadata.put("edition", editionCode == null ? "all" : editionCode);
        metadata.put("redirectUris", Integer.toString(redirectUris.size()));
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "OIDC_CLIENT_CREATED",
                "OIDC_CLIENT",
                id.toString(),
                metadata);
        return new OidcClientCreatedView(OidcClientView.from(row), clientSecret);
    }

    @Transactional
    public OidcClientView disable(
            OperatorPrincipal principal,
            UUID id,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireAdmin(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<OidcClientRow> replay = replay(key, OP_DISABLE);
        if (replay.isPresent()) {
            if (!replay.get().id().equals(id)) {
                throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotency key used for another client");
            }
            return OidcClientView.from(replay.get());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        OidcClientRow client = store.findClientById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "OIDC client not found"));
        if (!client.isActive()) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "OIDC client is already disabled");
        }
        Instant now = now();
        store.updateClientStatus(id, "DISABLED", reason, principal.operatorId(), now);
        var operation = operations.record(
                OP_DISABLE,
                "OIDC_CLIENT",
                id.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_PREFIX + id);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "OIDC_CLIENT_DISABLED",
                "OIDC_CLIENT",
                id.toString(),
                Map.of("operationId", operation.id().toString(), "clientId", client.clientId()));
        return OidcClientView.from(store.findClientById(id).orElseThrow());
    }

    @Transactional
    public OidcClientView enable(
            OperatorPrincipal principal,
            UUID id,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireAdmin(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<OidcClientRow> replay = replay(key, OP_ENABLE);
        if (replay.isPresent()) {
            if (!replay.get().id().equals(id)) {
                throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotency key used for another client");
            }
            return OidcClientView.from(replay.get());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        OidcClientRow client = store.findClientById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "OIDC client not found"));
        if (client.isActive()) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "OIDC client is already active");
        }
        Instant now = now();
        store.updateClientStatus(id, "ACTIVE", reason, principal.operatorId(), now);
        var operation = operations.record(
                OP_ENABLE,
                "OIDC_CLIENT",
                id.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_PREFIX + id);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "OIDC_CLIENT_ENABLED",
                "OIDC_CLIENT",
                id.toString(),
                Map.of("operationId", operation.id().toString(), "clientId", client.clientId()));
        return OidcClientView.from(store.findClientById(id).orElseThrow());
    }

    private Optional<OidcClientRow> replay(String key, String expectedType) {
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
        UUID id = UUID.fromString(reference.substring(REF_PREFIX.length()));
        return Optional.of(store.findClientById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Client no longer exists")));
    }

    private String nextClientId(String name) {
        String slug = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (slug.isEmpty()) {
            slug = "client";
        }
        if (slug.length() > 24) {
            slug = slug.substring(0, 24).replaceAll("-+$", "");
        }
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String candidate = "cc-" + slug + "-" + suffix;
        if (candidate.length() > 64) {
            candidate = candidate.substring(0, 64);
        }
        return candidate;
    }

    private static String requireIdempotencyKey(String raw) {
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

    private static String requireReason(String raw) {
        String reason = raw == null ? "" : raw.trim();
        if (reason.length() < 8 || reason.length() > 500) {
            throw invalid("reason must contain 8 to 500 characters");
        }
        return reason;
    }

    private static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", detail);
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    public record OidcClientView(
            UUID id,
            String clientId,
            String name,
            String clientType,
            String editionCode,
            List<String> redirectUris,
            List<String> postLogoutRedirectUris,
            List<String> scopes,
            String status,
            Instant createdAt,
            Instant updatedAt,
            Instant disabledAt,
            String disabledReason) {
        static OidcClientView from(OidcClientRow row) {
            return new OidcClientView(
                    row.id(),
                    row.clientId(),
                    row.name(),
                    row.clientType(),
                    row.editionCode(),
                    row.redirectUris(),
                    row.postLogoutRedirectUris(),
                    row.scopes(),
                    row.status(),
                    row.createdAt(),
                    row.updatedAt(),
                    row.disabledAt(),
                    row.disabledReason());
        }
    }

    public record OidcClientCreatedView(OidcClientView client, String clientSecret) {}
}
