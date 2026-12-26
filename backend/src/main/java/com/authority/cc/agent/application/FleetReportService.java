package com.authority.cc.agent.application;

import com.authority.cc.agent.application.BootstrapDiagnosticsService.FleetBootstrap;
import com.authority.cc.agent.domain.FleetReportCsv;
import com.authority.cc.editions.domain.EditionCodes;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.error.ApiException;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Export CSV du rapport de flotte de démarrage (L19, CC-ADR-029) : lecture seule, export audité. */
@Service
public class FleetReportService {

    private final BootstrapDiagnosticsService diagnostics;
    private final AuditService audit;

    public FleetReportService(BootstrapDiagnosticsService diagnostics, AuditService audit) {
        this.diagnostics = diagnostics;
        this.audit = audit;
    }

    public ExportedReport export(OperatorPrincipal principal, String rawEdition) {
        OperatorGuard.requireRead(principal);
        String edition = normalizeEdition(rawEdition);
        List<FleetBootstrap> fleet = diagnostics.fleet().stream()
                .filter(row -> edition == null || edition.equals(row.edition()))
                .sorted(Comparator.comparing(FleetBootstrap::instanceName)
                        .thenComparing(row -> row.installationId().toString()))
                .toList();
        String csv = FleetReportCsv.render(fleet.stream()
                .map(row -> new FleetReportCsv.Row(
                        row.installationId(),
                        row.instanceId(),
                        row.instanceName(),
                        row.edition(),
                        row.installationStatus(),
                        row.state().name(),
                        row.lastPullAt(),
                        row.lastRefusalAt()))
                .toList());
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("rowCount", String.valueOf(fleet.size()));
        metadata.put("edition", edition == null ? "" : edition);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "FLEET_REPORT_EXPORTED",
                "FLEET_REPORT",
                "bootstrap",
                metadata);
        return new ExportedReport(csv, fleet.size());
    }

    private static String normalizeEdition(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String edition = EditionCodes.normalize(raw);
        if (!EditionCodes.isValid(edition)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Unknown edition filter");
        }
        return edition;
    }

    public record ExportedReport(String csv, int rowCount) {}
}