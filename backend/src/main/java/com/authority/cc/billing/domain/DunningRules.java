package com.authority.cc.billing.domain;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/** Règles de relance (L27, CC-ADR-037) — niveaux 1/2/3 selon échéance, cadence minimale, arrêt si soldée. */
public final class DunningRules {

    public static final int MAX_LEVEL = 3;
    public static final List<Integer> DEFAULT_DAYS = List.of(7, 14, 30);

    private DunningRules() {}

    public static List<Integer> parseDays(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_DAYS;
        }
        String[] parts = raw.split(",");
        if (parts.length != MAX_LEVEL) {
            throw new IllegalArgumentException("Dunning days must contain exactly 3 thresholds");
        }
        List<Integer> days = new ArrayList<>();
        int previous = 0;
        for (String part : parts) {
            int value;
            try {
                value = Integer.parseInt(part.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid dunning threshold: " + part);
            }
            if (value < 1 || value <= previous) {
                throw new IllegalArgumentException("Dunning thresholds must be strictly increasing positive integers");
            }
            days.add(value);
            previous = value;
        }
        return List.copyOf(days);
    }

    public static long daysOverdue(LocalDate today, LocalDate dueDate) {
        if (today == null || dueDate == null) {
            return 0;
        }
        return Math.max(0, ChronoUnit.DAYS.between(dueDate, today));
    }

    public static boolean eligible(InvoiceStatus status, LocalDate dueDate, long balanceMinor, LocalDate today) {
        return status == InvoiceStatus.ISSUED
                && balanceMinor > 0
                && dueDate != null
                && today != null
                && dueDate.isBefore(today);
    }

    public static int dueLevel(long overdueDays, List<Integer> thresholds) {
        if (thresholds == null) {
            throw new IllegalArgumentException("thresholds are required");
        }
        int level = 0;
        for (int i = 0; i < thresholds.size() && i < MAX_LEVEL; i++) {
            if (overdueDays >= thresholds.get(i)) {
                level = i + 1;
            }
        }
        return level;
    }

    public static List<Integer> dueLevels(long overdueDays, List<Integer> thresholds) {
        int level = dueLevel(overdueDays, thresholds);
        List<Integer> levels = new ArrayList<>();
        for (int i = 1; i <= level; i++) {
            levels.add(i);
        }
        return List.copyOf(levels);
    }

    public static int nextManualLevel(int existingMaxLevel) {
        if (existingMaxLevel < 0) {
            throw new IllegalArgumentException("existingMaxLevel must be >= 0");
        }
        return existingMaxLevel >= MAX_LEVEL ? 0 : existingMaxLevel + 1;
    }
}
