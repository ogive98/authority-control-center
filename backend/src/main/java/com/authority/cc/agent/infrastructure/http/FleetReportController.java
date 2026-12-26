package com.authority.cc.agent.infrastructure.http;

import com.authority.cc.agent.application.FleetReportService;
import com.authority.cc.agent.application.FleetReportService.ExportedReport;
import com.authority.cc.identity.domain.OperatorPrincipal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/operator/bootstrap-report")
public class FleetReportController {

    private final FleetReportService reports;

    public FleetReportController(FleetReportService reports) {
        this.reports = reports;
    }

    @GetMapping
    public ResponseEntity<String> export(
            @RequestParam(value = "edition", required = false) String edition,
            @AuthenticationPrincipal OperatorPrincipal principal) {
        ExportedReport report = reports.export(principal, edition);
        String filename = "fleet-bootstrap-report-" + LocalDate.now(ZoneOffset.UTC) + ".csv";
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .header("X-Report-Row-Count", String.valueOf(report.rowCount()))
                .body(report.csv());
    }
}