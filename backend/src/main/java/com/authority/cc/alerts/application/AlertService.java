package com.authority.cc.alerts.application;

import com.authority.cc.alerts.domain.AlertSigner;
import com.authority.cc.alerts.infrastructure.persistence.AlertStore;
import com.authority.cc.alerts.infrastructure.persistence.AlertStore.DeliveryRow;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.StepUpService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.error.ApiException;
import com.authority.cc.slo.application.SloService.SloAlert;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** Canaux d'alerte : journal applicatif et webhook sortant signé HMAC, livraisons persistées (CC-ADR-025). */
@Service
public class AlertService {

    private static final Logger log = LoggerFactory.getLogger(AlertService.class);

    public static final String CHANNEL_LOG = "LOG";
    public static final String CHANNEL_WEBHOOK = "WEBHOOK";
    public static final String TEST_CODE = "ALERT_TEST";
    private static final String OP_TEST = "ALERT_TEST_SEND";
    private static final String REF_TEST = "alert-test:";
    private static final int MAX_ERROR_LENGTH = 200;

    public record ChannelView(String key, boolean configured, String detail) {}

    public record ChannelsView(
            List<ChannelView> channels,
            long repeatIntervalSeconds,
            long retryDelaySeconds,
            int maxAttempts,
            Instant generatedAt) {}

    public record DeliveryView(
            UUID id,
            String channel,
            String alertCode,
            String severity,
            String dedupeKey,
            int attempt,
            String status,
            Integer httpStatus,
            String error,
            int durationMs,
            Instant createdAt) {}

    public record DeliveriesPage(List<DeliveryView> items) {}

    private final AlertStore store;
    private final StepUpService stepUp;
    private final OperationService operations;
    private final AuditService audit;
    private final ObjectMapper json;
    private final String webhookUrl;
    private final String webhookSecret;
    private final Duration webhookTimeout;
    private final Duration repeatInterval;
    private final Duration retryDelay;
    private final int maxAttempts;
    private final HttpClient http;

    public AlertService(
            AlertStore store,
            StepUpService stepUp,
            OperationService operations,
            AuditService audit,
            ObjectMapper json,
            @Value("${cc.alerts.webhook-url:}") String webhookUrl,
            @Value("${cc.alerts.webhook-secret:}") String webhookSecret,
            @Value("${cc.alerts.webhook-timeout:PT5S}") Duration webhookTimeout,
            @Value("${cc.alerts.repeat-interval:PT6H}") Duration repeatInterval,
            @Value("${cc.alerts.retry-delay:PT1M}") Duration retryDelay,
            @Value("${cc.alerts.max-attempts:3}") int maxAttempts) {
        this.store = store;
        this.stepUp = stepUp;
        this.operations = operations;
        this.audit = audit;
        this.json = json;
        this.webhookUrl = webhookUrl == null ? "" : webhookUrl.trim();
        this.webhookSecret = webhookSecret == null ? "" : webhookSecret.trim();
        this.webhookTimeout = webhookTimeout;
        this.repeatInterval = repeatInterval;
        this.retryDelay = retryDelay;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.http = HttpClient.newBuilder().connectTimeout(webhookTimeout).build();
    }

    public boolean webhookConfigured() {
        return !webhookUrl.isEmpty();
    }

    public ChannelsView channels() {
        List<ChannelView> channels = new ArrayList<>();
        channels.add(new ChannelView(CHANNEL_LOG, true, "journal applicatif (SLO_ALERT)"));
        channels.add(new ChannelView(
                CHANNEL_WEBHOOK,
                webhookConfigured(),
                webhookConfigured() ? "webhook sortant signé HMAC-SHA256" : "non configuré (CC_ALERT_WEBHOOK_URL)"));
        return new ChannelsView(
                channels, repeatInterval.toSeconds(), retryDelay.toSeconds(), maxAttempts, now());
    }

    public DeliveriesPage deliveries(int limit) {
        int bounded = Math.max(1, Math.min(limit, 200));
        return new DeliveriesPage(store.list(bounded).stream().map(AlertService::toView).toList());
    }

    /** Envoie les alertes actives au canal webhook selon la cadence, les tentatives et la déduplication. */
    public void dispatch(List<SloAlert> alerts) {
        if (!webhookConfigured()) {
            return;
        }
        Instant now = now();
        for (SloAlert alert : alerts) {
            if ("INFO".equals(alert.severity())) {
                continue;
            }
            String dedupeKey = AlertSigner.dedupeKey(alert.code(), alert.subjectId(), alert.severity());
            Optional<DeliveryRow> last = store.latestForChannel(dedupeKey, CHANNEL_WEBHOOK);
            int attempt = 1;
            if (last.isPresent()) {
                DeliveryRow row = last.get();
                if ("SENT".equals(row.status())) {
                    if (now.isBefore(row.createdAt().plus(repeatInterval))) {
                        continue;
                    }
                } else {
                    if (row.attempt() >= maxAttempts) {
                        continue;
                    }
                    if (now.isBefore(row.createdAt().plus(retryDelay))) {
                        continue;
                    }
                    attempt = row.attempt() + 1;
                }
            }
            sendWebhook(alert, dedupeKey, attempt);
        }
    }

    public DeliveryView sendTest(
            OperatorPrincipal principal, String rawReason, String stepUpCode, String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replay(key);
        if (replay.isPresent()) {
            return store.findById(replay.get()).map(AlertService::toView).orElseThrow(() -> new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotent alert test result is unavailable"));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        if (!webhookConfigured()) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "No external alert channel is configured");
        }
        Instant now = now();
        SloAlert alert = new SloAlert(
                TEST_CODE,
                "INFO",
                "SYSTEM",
                "channel-test",
                "Test de canal d'alerte",
                now,
                "Test manuel du canal d'alerte demandé par un opérateur");
        log.info("ALERT_TEST {} {} {}", alert.code(), alert.subjectId(), alert.message());
        DeliveryRow row = sendWebhook(alert, AlertSigner.dedupeKey(TEST_CODE, UUID.randomUUID().toString(), "INFO"), 1);
        var operation = operations.record(
                OP_TEST, "ALERT_DELIVERY", row.id().toString(), principal.operatorId(), reason, "L2", key,
                REF_TEST + row.id());
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("operationId", operation.id().toString());
        metadata.put("deliveryId", row.id().toString());
        metadata.put("channel", row.channel());
        metadata.put("status", row.status());
        if (row.httpStatus() != null) {
            metadata.put("httpStatus", row.httpStatus().toString());
        }
        audit.append(
                "OPERATOR", principal.operatorId().toString(), "ALERT_TEST_SENT", "ALERT_DELIVERY", row.id().toString(),
                metadata);
        return toView(row);
    }

    private DeliveryRow sendWebhook(SloAlert alert, String dedupeKey, int attempt) {
        UUID id = UUID.randomUUID();
        Instant createdAt = now();
        long startedAt = System.nanoTime();
        String status = "FAILED";
        Integer httpStatus = null;
        String error = null;
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("version", 1);
            payload.put("source", "authority-control-center");
            payload.put("code", alert.code());
            payload.put("severity", alert.severity());
            payload.put("subjectType", alert.subjectType());
            payload.put("subjectId", alert.subjectId());
            payload.put("subjectLabel", alert.subjectLabel());
            payload.put("message", alert.message());
            payload.put("observedAt", alert.observedAt() == null ? createdAt.toString() : alert.observedAt().toString());
            String body = json.writeValueAsString(payload);
            long timestamp = createdAt.getEpochSecond();
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(webhookUrl))
                    .timeout(webhookTimeout)
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "authority-control-center-alerts/1")
                    .header(AlertSigner.TIMESTAMP_HEADER, Long.toString(timestamp))
                    .header(AlertSigner.ALERT_ID_HEADER, id.toString())
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            if (!webhookSecret.isEmpty()) {
                request.header(AlertSigner.SIGNATURE_HEADER, AlertSigner.sign(webhookSecret, timestamp, body));
            }
            HttpResponse<Void> response = http.send(request.build(), HttpResponse.BodyHandlers.discarding());
            httpStatus = response.statusCode();
            if (httpStatus >= 200 && httpStatus < 300) {
                status = "SENT";
            } else {
                error = "HTTP " + httpStatus;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            error = "INTERRUPTED";
        } catch (HttpTimeoutException e) {
            error = "TIMEOUT";
        } catch (Exception e) {
            error = e.getClass().getSimpleName();
        }
        int durationMs = (int) Math.min(Integer.MAX_VALUE, Math.max(0, (System.nanoTime() - startedAt) / 1_000_000));
        DeliveryRow row = new DeliveryRow(
                id, CHANNEL_WEBHOOK, alert.code(), alert.severity(), dedupeKey, attempt, status, httpStatus,
                truncate(error), durationMs, createdAt);
        store.insert(row);
        if ("FAILED".equals(status)) {
            log.warn("ALERT_WEBHOOK_FAILED {} attempt={} error={}", alert.code(), attempt, row.error());
        }
        return row;
    }

    private Optional<UUID> replay(String key) {
        var existing = operations.findByIdempotencyKey(key);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        if (!OP_TEST.equals(existing.get().operationType())) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotency key already used for another operation");
        }
        String reference = existing.get().resultReference();
        if (reference == null || !reference.startsWith(REF_TEST)) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotent operation result is unavailable");
        }
        try {
            return Optional.of(UUID.fromString(reference.substring(REF_TEST.length())));
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotent operation result is unavailable");
        }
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
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "reason must be between 8 and 500 characters");
        }
        return reason;
    }

    private static String truncate(String error) {
        if (error == null) {
            return null;
        }
        return error.length() <= MAX_ERROR_LENGTH ? error : error.substring(0, MAX_ERROR_LENGTH);
    }

    private static DeliveryView toView(DeliveryRow row) {
        return new DeliveryView(
                row.id(), row.channel(), row.alertCode(), row.severity(), row.dedupeKey(), row.attempt(), row.status(),
                row.httpStatus(), row.error(), row.durationMs(), row.createdAt());
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MILLIS);
    }
}
