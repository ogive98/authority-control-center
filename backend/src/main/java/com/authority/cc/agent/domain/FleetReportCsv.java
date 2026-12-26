package com.authority.cc.agent.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Rendu CSV du rapport de flotte (L19, CC-ADR-029) — RFC 4180, CRLF, échappement des guillemets
 * et neutralisation des débuts de cellule interprétables comme formule par un tableur.
 */
public final class FleetReportCsv {

    private static final String HEADER =
            "installationId,instanceId,instanceName,edition,installationStatus,state,lastPullAt,lastRefusalAt";

    private FleetReportCsv() {}

    public static String render(List<Row> rows) {
        StringBuilder out = new StringBuilder(HEADER).append("\r\n");
        for (Row row : rows) {
            out.append(cell(row.installationId().toString())).append(',')
                    .append(cell(row.instanceId().toString())).append(',')
                    .append(cell(row.instanceName())).append(',')
                    .append(cell(row.edition())).append(',')
                    .append(cell(row.installationStatus())).append(',')
                    .append(cell(row.state())).append(',')
                    .append(cell(row.lastPullAt() == null ? null : row.lastPullAt().toString())).append(',')
                    .append(cell(row.lastRefusalAt() == null ? null : row.lastRefusalAt().toString()))
                    .append("\r\n");
        }
        return out.toString();
    }

    private static String cell(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        String safe = value;
        char first = safe.charAt(0);
        if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
            safe = "'" + safe;
        }
        if (safe.contains("\"") || safe.contains(",") || safe.contains("\n") || safe.contains("\r")) {
            return "\"" + safe.replace("\"", "\"\"") + "\"";
        }
        return safe;
    }

    public record Row(
            UUID installationId,
            UUID instanceId,
            String instanceName,
            String edition,
            String installationStatus,
            String state,
            Instant lastPullAt,
            Instant lastRefusalAt) {}
}