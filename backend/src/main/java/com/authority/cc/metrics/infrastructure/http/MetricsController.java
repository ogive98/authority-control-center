package com.authority.cc.metrics.infrastructure.http;

import com.authority.cc.metrics.application.MetricsService;
import com.authority.cc.metrics.domain.MetricsRules;
import com.authority.cc.shared.error.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Point de scrape Prometheus hors Actuator (Actuator reste limité à health,info — CC-ADR-020), jeton Bearer. */
@RestController
public class MetricsController {

    private static final MediaType PROMETHEUS_TEXT = MediaType.parseMediaType("text/plain; version=0.0.4; charset=utf-8");

    private final MetricsService metrics;

    public MetricsController(MetricsService metrics) {
        this.metrics = metrics;
    }

    @GetMapping("/control/v1/metrics/prometheus")
    public ResponseEntity<String> prometheus(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        if (!metrics.enabled()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Metrics endpoint is disabled");
        }
        if (!MetricsRules.bearerMatches(metrics.scrapeToken(), authorization)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "CC.UNAUTHORIZED", "Invalid metrics token");
        }
        return ResponseEntity.ok()
                .contentType(PROMETHEUS_TEXT)
                .header("Cache-Control", "no-store")
                .body(metrics.scrape());
    }
}
