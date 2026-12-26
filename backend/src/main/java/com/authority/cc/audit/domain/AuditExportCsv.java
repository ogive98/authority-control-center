package com.authority.cc.audit.domain;

import com.authority.cc.shared.csv.Csv;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Rendu CSV de l'export du journal d'audit (L20, CC-ADR-030) — RFC 4180, CRLF, anti-injection de
 * formule. Chaque ligne porte les champs du chaînage (métadonnées jsonb à re-canoniser, prevHash, hash) pour
 * permettre une vérification hors ligne de l'intégrité dans l'ordre des séquences croissantes.
 */
public final class AuditExportCsv {

    private static final String HEADER =
            "sequence,id,occurredAt,actorType,actorId,action,targetType,targetId,metadata,correlationId,prevHash,hash";

    private AuditExportCsv() {}

    public static String render(List<Row> rows) {
        StringBuilder out = new StringBuilder(HEADER).append("\r\n");
        for (Row row : rows) {
            out.append(Csv.row(List.of(
                    Long.toString(row.sequence()),
                    row.id().toString(),
                    row.occurredAt().toString(),
                    nullToEmpty(row.actorType()),
                    nullToEmpty(row.actorId()),
                    nullToEmpty(row.action()),
                    nullToEmpty(row.targetType()),
                    nullToEmpty(row.targetId()),
                    nullToEmpty(row.canonicalMetadata()),
                    nullToEmpty(row.correlationId()),
                    nullToEmpty(row.prevHash()),
                    nullToEmpty(row.hash()))));
        }
        return out.toString();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    public record Row(
            long sequence,
            UUID id,
            Instant occurredAt,
            String actorType,
            String actorId,
            String action,
            String targetType,
            String targetId,
            String canonicalMetadata,
            String correlationId,
            String prevHash,
            String hash) {}
}