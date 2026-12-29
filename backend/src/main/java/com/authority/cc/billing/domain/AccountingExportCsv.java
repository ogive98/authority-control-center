package com.authority.cc.billing.domain;

import com.authority.cc.shared.csv.Csv;
import java.time.LocalDate;
import java.util.List;

/**
 * Rendu CSV de l'export comptable (L27, CC-ADR-037) — RFC 4180, CRLF, montants signés en unités
 * mineures, ventilation par devise. Les champs texte sont neutralisés contre l'injection de formule.
 */
public final class AccountingExportCsv {

    private static final String HEADER =
            "entryDate,type,number,invoiceNumber,customerName,currency,subtotalMinor,taxRateBp,taxMinor,totalMinor,reference";

    private AccountingExportCsv() {}

    public static String render(List<Row> rows) {
        StringBuilder out = new StringBuilder(HEADER).append("\r\n");
        for (Row row : rows) {
            out.append(Csv.cell(row.entryDate() == null ? "" : row.entryDate().toString()))
                    .append(',')
                    .append(Csv.cell(row.type()))
                    .append(',')
                    .append(Csv.cell(row.number()))
                    .append(',')
                    .append(Csv.cell(row.invoiceNumber()))
                    .append(',')
                    .append(Csv.cell(row.customerName()))
                    .append(',')
                    .append(Csv.cell(row.currency()))
                    .append(',')
                    .append(Long.toString(row.subtotalMinor()))
                    .append(',')
                    .append(Integer.toString(row.taxRateBp()))
                    .append(',')
                    .append(Long.toString(row.taxMinor()))
                    .append(',')
                    .append(Long.toString(row.totalMinor()))
                    .append(',')
                    .append(Csv.cell(row.reference()))
                    .append("\r\n");
        }
        return out.toString();
    }

    public static int typeOrder(String type) {
        return switch (type == null ? "" : type) {
            case "INVOICE" -> 0;
            case "CREDIT_NOTE" -> 1;
            case "PAYMENT" -> 2;
            default -> 3;
        };
    }

    public record Row(
            LocalDate entryDate,
            String type,
            String number,
            String invoiceNumber,
            String customerName,
            String currency,
            long subtotalMinor,
            int taxRateBp,
            long taxMinor,
            long totalMinor,
            String reference) {}
}
