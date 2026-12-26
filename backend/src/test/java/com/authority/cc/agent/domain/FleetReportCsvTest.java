package com.authority.cc.agent.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FleetReportCsvTest {

    private static final UUID INSTALLATION = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID INSTANCE = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final Instant PULLED_AT = Instant.parse("2026-12-26T06:00:00Z");

    private static FleetReportCsv.Row row(String name, Instant lastRefusalAt) {
        return new FleetReportCsv.Row(
                INSTALLATION, INSTANCE, name, "pro", "ACTIVE", "HEALTHY", PULLED_AT, lastRefusalAt);
    }

    @Test
    void emptyReportIsHeaderOnly() {
        assertEquals(
                "installationId,instanceId,instanceName,edition,installationStatus,state,lastPullAt,lastRefusalAt\r\n",
                FleetReportCsv.render(List.of()));
    }

    @Test
    void plainRowUsesCrlfAndIsoInstants() {
        String csv = FleetReportCsv.render(List.of(row("Instance Pilote", null)));
        String[] lines = csv.split("\r\n");
        assertEquals(2, lines.length);
        assertEquals(
                INSTALLATION + "," + INSTANCE + ",Instance Pilote,pro,ACTIVE,HEALTHY,2026-12-26T06:00:00Z,",
                lines[1]);
    }

    @Test
    void quotesCommasAndNewlinesAreEscaped() {
        String csv = FleetReportCsv.render(List.of(row("Ferme \"Covelli\", SARL\nSiège 2", null)));
        assertEquals(
                INSTALLATION + "," + INSTANCE + ",\"Ferme \"\"Covelli\"\", SARL\nSiège 2\",pro,ACTIVE,HEALTHY,"
                        + "2026-12-26T06:00:00Z,",
                csv.split("\r\n", 2)[1].replace("\r\n", ""));
    }

    @Test
    void formulaPrefixesAreNeutralized() {
        for (String name : List.of("=SUM(A1)", "+cmd", "-2+3", "@import", "\tcell")) {
            String csv = FleetReportCsv.render(List.of(row(name, null)));
            String nameCell = csv.split("\r\n")[1].split(",")[2];
            assertEquals("'" + name, nameCell);
        }
    }

    @Test
    void refusalTimestampIsRendered() {
        Instant refusedAt = Instant.parse("2026-12-26T07:30:00Z");
        String csv = FleetReportCsv.render(List.of(row("Instance", refusedAt)));
        assertEquals(
                INSTALLATION + "," + INSTANCE + ",Instance,pro,ACTIVE,HEALTHY,2026-12-26T06:00:00Z,2026-12-26T07:30:00Z",
                csv.split("\r\n")[1]);
    }
}