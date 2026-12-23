package com.authority.cc.slo.domain;

public record SloTargets(
        double availabilityPercent,
        int loginP95Ms,
        int heartbeatP95Ms,
        int licenseP95Ms,
        int backupMaxAgeHours,
        int restoreMaxAgeDays) {

    public SloTargets {
        if (availabilityPercent <= 0 || availabilityPercent > 100) {
            throw new IllegalArgumentException("availabilityPercent must be in (0, 100]");
        }
        if (loginP95Ms <= 0 || heartbeatP95Ms <= 0 || licenseP95Ms <= 0) {
            throw new IllegalArgumentException("Latency targets must be positive");
        }
        if (backupMaxAgeHours <= 0 || restoreMaxAgeDays <= 0) {
            throw new IllegalArgumentException("Backup and restore max ages must be positive");
        }
    }

    public int p95TargetMs(SloEndpoint endpoint) {
        return switch (endpoint) {
            case LOGIN -> loginP95Ms;
            case HEARTBEAT -> heartbeatP95Ms;
            case LICENSE -> licenseP95Ms;
            case HEALTH -> throw new IllegalArgumentException("No latency target for health");
        };
    }

    public double errorBudgetMinutes28d() {
        return 28.0 * 24 * 60 * (100.0 - availabilityPercent) / 100.0;
    }
}
