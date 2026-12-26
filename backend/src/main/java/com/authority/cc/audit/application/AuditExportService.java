package com.authority.cc.audit.application;

import com.authority.cc.audit.domain.AuditExportCsv;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.audit.AuditService.AuditFilter;
import com.authority.cc.shared.audit.AuditService.ExportRow;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Export CSV du journal d'audit (L20, CC-ADR-030) : lecture seule, export audité, intégrité vérifiable. */
@Service
public class AuditExportService {

    private final AuditService audit;
    private final int maxRows;

    public AuditExportService(AuditService audit, @Value("${cc.audit-export.max-rows:10000}") int maxRows) {
        this.audit = audit;
        this.maxRows = maxRows;
    }

    public ExportedAudit export(OperatorPrincipal principal, AuditFilter filter) {
        OperatorGuard.requireAuditRead(principal);
        List<ExportRow> rows = audit.exportRows(filter, maxRows + 1);
        boolean truncated = rows.size() > maxRows;
        List<ExportRow> kept = truncated ? rows.subList(0, maxRows) : rows;
        String csv = AuditExportCsv.render(kept.stream()
                .map(row -> new AuditExportCsv.Row(
                        row.sequence(),
                        row.id(),
                        row.occurredAt(),
                        row.actorType(),
                        row.actorId(),
                        row.action(),
                        row.targetType(),
                        row.targetId(),
                        row.canonicalMetadata(),
                        row.correlationId(),
                        row.prevHash(),
                        row.hash()))
                .toList());
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("rowCount", String.valueOf(kept.size()));
        metadata.put("truncated", String.valueOf(truncated));
        metadata.put("targetType", filter == null || filter.targetType() == null ? "" : filter.targetType());
        metadata.put("targetId", filter == null || filter.targetId() == null ? "" : filter.targetId());
        metadata.put("action", filter == null || filter.action() == null ? "" : filter.action());
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "AUDIT_EXPORTED",
                "AUDIT",
                "export",
                metadata);
        return new ExportedAudit(csv, kept.size(), truncated);
    }

    public record ExportedAudit(String csv, int rowCount, boolean truncated) {}
}