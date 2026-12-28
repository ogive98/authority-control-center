package com.authority.cc.metrics.application;

import com.authority.cc.agent.application.BootstrapDiagnosticsService;
import com.authority.cc.agent.domain.BootstrapDiagnostics;
import com.authority.cc.licensing.application.SigningKeyService;
import com.authority.cc.metrics.infrastructure.persistence.MetricsStore;
import com.authority.cc.slo.application.ExternalSupervisionService;
import com.authority.cc.slo.application.SloService;
import com.authority.cc.slo.domain.SloEndpoint;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Métriques Prometheus et métier agrégées, exposées sur un point de scrape dédié à jeton (CC-ADR-025). */
@Service
public class MetricsService {

    private static final Logger log = LoggerFactory.getLogger(MetricsService.class);

    private final PrometheusMeterRegistry registry;
    private final MetricsStore store;
    private final SloService slo;
    private final ExternalSupervisionService externalSupervision;
    private final BootstrapDiagnosticsService bootstrapDiagnostics;
    private final SigningKeyService signingKeys;
    private final String scrapeToken;

    private final AtomicLong customersActive;
    private final AtomicLong instancesActive;
    private final AtomicLong installationsActive;
    private final AtomicLong licensesIssued;
    private final AtomicLong licensesRevoked;
    private final AtomicLong subscriptionsActive;
    private final AtomicLong invoicesOpen;
    private final AtomicLong ticketsOpen;
    private final AtomicLong portalAccountsActive;
    private final AtomicLong oidcClientsActive;
    private final AtomicLong approvalsPending;
    private final AtomicLong alertDeliveriesFailed;
    private final AtomicLong runtimeBootstrapPulls24h;
    private final AtomicLong runtimeBootstrapRefusals24h;
    private final AtomicLong runtimeBootstrapStaleInstallations;
    private final AtomicLong signingKeyAgeSeconds;
    private final AtomicLong signingKeyOverlapActive;

    private final AtomicReference<Double> availabilityPercent = new AtomicReference<>(null);
    private final AtomicReference<Double> externalProbeUp = new AtomicReference<>(null);
    private final AtomicReference<Double> externalAvailabilityPercent = new AtomicReference<>(null);
    private final AtomicReference<Double> externalProbeAgeSeconds = new AtomicReference<>(null);
    private final Map<SloEndpoint, AtomicLong> sloRequests = new EnumMap<>(SloEndpoint.class);
    private final Map<SloEndpoint, AtomicLong> sloErrors = new EnumMap<>(SloEndpoint.class);
    private final Map<SloEndpoint, AtomicLong> sloP95Ms = new EnumMap<>(SloEndpoint.class);

    public MetricsService(
            PrometheusMeterRegistry registry,
            MetricsStore store,
            SloService slo,
            ExternalSupervisionService externalSupervision,
            BootstrapDiagnosticsService bootstrapDiagnostics,
            SigningKeyService signingKeys,
            @Value("${cc.metrics.scrape-token:}") String scrapeToken,
            @Value("${cc.build.version:0.1.0-SNAPSHOT}") String buildVersion) {
        this.registry = registry;
        this.store = store;
        this.slo = slo;
        this.externalSupervision = externalSupervision;
        this.bootstrapDiagnostics = bootstrapDiagnostics;
        this.signingKeys = signingKeys;
        this.scrapeToken = scrapeToken == null ? "" : scrapeToken.trim();
        Gauge.builder("cc.build.info", () -> 1)
                .description("Control Center build information")
                .tag("version", buildVersion)
                .register(registry);
        Gauge.builder("cc.slo.availability.percent", availabilityPercent, ref -> {
                    Double value = ref.get();
                    return value == null ? Double.NaN : value;
                })
                .description("Disponibilité sur 24 h (pourcentage, cible SLO)")
                .register(registry);
        Gauge.builder("cc.slo.external.probe.up", externalProbeUp, ref -> {
                    Double value = ref.get();
                    return value == null ? Double.NaN : value;
                })
                .description("Sonde externe : 1 si UP, 0 si DOWN/STALE/MISSING")
                .register(registry);
        Gauge.builder("cc.slo.external.availability.percent", externalAvailabilityPercent, ref -> {
                    Double value = ref.get();
                    return value == null ? Double.NaN : value;
                })
                .description("Disponibilité externe sur 24 h (pourcentage)")
                .register(registry);
        Gauge.builder("cc.slo.external.probe.age.seconds", externalProbeAgeSeconds, ref -> {
                    Double value = ref.get();
                    return value == null ? Double.NaN : value;
                })
                .description("Âge du dernier relevé de la sonde externe (secondes)")
                .register(registry);
        customersActive = gauge("cc.business.customers.active");
        instancesActive = gauge("cc.business.instances.active");
        installationsActive = gauge("cc.business.installations.active");
        licensesIssued = gauge("cc.business.licenses.issued");
        licensesRevoked = gauge("cc.business.licenses.revoked");
        subscriptionsActive = gauge("cc.business.subscriptions.active");
        invoicesOpen = gauge("cc.business.invoices.open");
        ticketsOpen = gauge("cc.business.tickets.open");
        portalAccountsActive = gauge("cc.business.portal_accounts.active");
        oidcClientsActive = gauge("cc.business.oidc_clients.active");
        approvalsPending = gauge("cc.business.approvals.pending");
        alertDeliveriesFailed = gauge("cc.business.alert_deliveries.failed");
        runtimeBootstrapPulls24h = gauge("cc.business.runtime_bootstrap.pulls_24h");
        runtimeBootstrapRefusals24h = gauge("cc.business.runtime_bootstrap.refusals_24h");
        runtimeBootstrapStaleInstallations = gauge("cc.business.runtime_bootstrap.stale_installations");
        signingKeyAgeSeconds = gauge("cc.business.signing_key.age_seconds");
        signingKeyOverlapActive = gauge("cc.business.signing_key.overlap_active");
        for (SloEndpoint endpoint : SloEndpoint.values()) {
            sloRequests.put(endpoint, taggedGauge("cc.slo.requests", endpoint, "Requêtes échantillonnées sur 24 h"));
            sloErrors.put(endpoint, taggedGauge("cc.slo.errors", endpoint, "Erreurs échantillonnées sur 24 h"));
            sloP95Ms.put(endpoint, taggedGauge("cc.slo.p95.ms", endpoint, "Latence p95 conservatrice sur 24 h"));
        }
    }

    public boolean enabled() {
        return !scrapeToken.isEmpty();
    }

    public String scrapeToken() {
        return scrapeToken;
    }

    public String scrape() {
        refresh();
        return registry.scrape();
    }

    public void refresh() {
        Instant now = Instant.now();
        MetricsStore.Snapshot snapshot = store.snapshot(now.minus(Duration.ofHours(24)));
        customersActive.set(snapshot.customersActive());
        instancesActive.set(snapshot.instancesActive());
        installationsActive.set(snapshot.installationsActive());
        licensesIssued.set(snapshot.licensesIssued());
        licensesRevoked.set(snapshot.licensesRevoked());
        subscriptionsActive.set(snapshot.subscriptionsActive());
        invoicesOpen.set(snapshot.invoicesOpen());
        ticketsOpen.set(snapshot.ticketsOpen());
        portalAccountsActive.set(snapshot.portalAccountsActive());
        oidcClientsActive.set(snapshot.oidcClientsActive());
        approvalsPending.set(snapshot.approvalsPending());
        alertDeliveriesFailed.set(snapshot.alertDeliveriesFailed());
        runtimeBootstrapPulls24h.set(snapshot.runtimeBootstrapPulls24h());
        runtimeBootstrapRefusals24h.set(snapshot.runtimeBootstrapRefusals24h());
        try {
            long stale = bootstrapDiagnostics.fleet().stream()
                    .filter(row -> "ACTIVE".equals(row.installationStatus())
                            && row.state() == BootstrapDiagnostics.State.STALE)
                    .count();
            runtimeBootstrapStaleInstallations.set(stale);
        } catch (RuntimeException ex) {
            log.warn("Runtime bootstrap diagnostics metrics refresh failed");
        }
        try {
            var external = externalSupervision.status(now);
            if (!external.configured()) {
                externalProbeUp.set(null);
                externalAvailabilityPercent.set(null);
                externalProbeAgeSeconds.set(null);
            } else {
                externalProbeUp.set("UP".equals(external.state()) ? 1.0 : 0.0);
                externalAvailabilityPercent.set(external.availabilityPercent24h());
                externalProbeAgeSeconds.set(external.latest() == null
                        ? null
                        : (double) Math.max(0, Duration.between(external.latest().checkedAt(), now).toSeconds()));
            }
        } catch (RuntimeException ex) {
            log.warn("External supervision metrics refresh failed");
        }
        try {
            var rotation = signingKeys.rotationStatus();
            signingKeyAgeSeconds.set(rotation.activeKey().ageSeconds());
            signingKeyOverlapActive.set(rotation.overlap() != null && rotation.overlap().active() ? 1 : 0);
        } catch (RuntimeException ex) {
            log.warn("Signing key rotation metrics refresh failed");
        }
        try {
            var overview = slo.overview("24h");
            availabilityPercent.set(overview.availability().availabilityPercent());
            for (var latency : overview.latencies()) {
                SloEndpoint endpoint = SloEndpoint.fromKey(latency.endpoint());
                setIfPresent(sloRequests, endpoint, latency.requests());
                setIfPresent(sloErrors, endpoint, latency.errors());
                setIfPresent(sloP95Ms, endpoint, latency.p95Ms() == null ? null : latency.p95Ms().longValue());
            }
        } catch (RuntimeException ex) {
            log.warn("SLO metrics refresh failed");
        }
    }

    private AtomicLong gauge(String name) {
        AtomicLong value = new AtomicLong();
        Gauge.builder(name, value, AtomicLong::get).register(registry);
        return value;
    }

    private AtomicLong taggedGauge(String name, SloEndpoint endpoint, String description) {
        AtomicLong value = new AtomicLong();
        Gauge.builder(name, value, AtomicLong::get)
                .description(description)
                .tag("endpoint", endpoint.key())
                .register(registry);
        return value;
    }

    private static void setIfPresent(Map<SloEndpoint, AtomicLong> gauges, SloEndpoint endpoint, Long value) {
        AtomicLong gauge = gauges.get(endpoint);
        if (gauge != null && value != null) {
            gauge.set(value);
        }
    }
}
