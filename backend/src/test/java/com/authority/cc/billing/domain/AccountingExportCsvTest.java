package com.authority.cc.billing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class AccountingExportCsvTest {

    @Test
    void rendersHeaderSignedAmountsAndNeutralizesTextCells() {
        String csv = AccountingExportCsv.render(List.of(
                new AccountingExportCsv.Row(
                        LocalDate.of(2026, 12, 1), "INVOICE", "INV-2026-000001", "INV-2026-000001",
                        "=Client, Test", "EUR", 1000, 2000, 200, 1200, "2026.1"),
                new AccountingExportCsv.Row(
                        LocalDate.of(2026, 12, 2), "CREDIT_NOTE", "AV-2026-000001", "INV-2026-000001",
                        "Client", "EUR", -300, 2000, -60, -360, "+avoir"),
                new AccountingExportCsv.Row(
                        LocalDate.of(2026, 12, 3), "PAYMENT", "pay-1", "INV-2026-000001",
                        "Client", "EUR", 0, 0, 0, 1200, "BANK_TRANSFER:ref")));
        String[] lines = csv.split("\r\n");
        assertEquals(
                "entryDate,type,number,invoiceNumber,customerName,currency,subtotalMinor,taxRateBp,taxMinor,totalMinor,reference",
                lines[0]);
        assertTrue(lines[1].contains("'=Client, Test") || lines[1].contains("\"'=Client, Test\""), lines[1]);
        assertTrue(lines[1].endsWith(",1200,2026.1"), lines[1]);
        assertTrue(lines[2].contains(",-300,2000,-60,-360,'+avoir"), lines[2]);
        assertTrue(lines[3].endsWith(",0,0,0,1200,BANK_TRANSFER:ref"), lines[3]);
        assertEquals(4, lines.length);
        assertTrue(csv.endsWith("\r\n"));
    }

    @Test
    void typeOrderPlacesInvoicesThenCreditNotesThenPayments() {
        assertEquals(0, AccountingExportCsv.typeOrder("INVOICE"));
        assertEquals(1, AccountingExportCsv.typeOrder("CREDIT_NOTE"));
        assertEquals(2, AccountingExportCsv.typeOrder("PAYMENT"));
        assertEquals(3, AccountingExportCsv.typeOrder("OTHER"));
        assertEquals(3, AccountingExportCsv.typeOrder(null));
    }

    @Test
    void emptyExportStillHasHeader() {
        assertEquals(
                "entryDate,type,number,invoiceNumber,customerName,currency,subtotalMinor,taxRateBp,taxMinor,totalMinor,reference\r\n",
                AccountingExportCsv.render(List.of()));
    }
}
