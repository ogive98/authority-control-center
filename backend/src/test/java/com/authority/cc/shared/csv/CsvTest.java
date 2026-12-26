package com.authority.cc.shared.csv;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class CsvTest {

    @Test
    void nullAndEmptyBecomeEmptyCell() {
        assertEquals("", Csv.cell(null));
        assertEquals("", Csv.cell(""));
    }

    @Test
    void plainValueIsUnchanged() {
        assertEquals("Instance Pilote", Csv.cell("Instance Pilote"));
    }

    @Test
    void formulaPrefixesAreNeutralized() {
        for (String value : List.of("=SUM(A1)", "+cmd", "-2+3", "@import", "\tcell")) {
            assertEquals("'" + value, Csv.cell(value));
        }
    }

    @Test
    void quotesCommasAndNewlinesAreQuotedAndDoubled() {
        assertEquals("\"a,b\"", Csv.cell("a,b"));
        assertEquals("\"say \"\"hi\"\"\"", Csv.cell("say \"hi\""));
        assertEquals("\"line1\nline2\"", Csv.cell("line1\nline2"));
        assertEquals("\"line1\rline2\"", Csv.cell("line1\rline2"));
    }

    @Test
    void formulaPrefixWithCommaIsBothNeutralizedAndQuoted() {
        assertEquals("\"'=1,2\"", Csv.cell("=1,2"));
        assertEquals("\"'\rcell\"", Csv.cell("\rcell"));
    }

    @Test
    void rowJoinsWithCommaAndCrlf() {
        assertEquals("a,b,c\r\n", Csv.row(List.of("a", "b", "c")));
        assertEquals("a,,c\r\n", Csv.row(Arrays.asList("a", null, "c")));
        assertEquals("\r\n", Csv.row(List.of()));
    }
}