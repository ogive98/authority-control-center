package com.authority.cc.slo.domain;

public final class SloMath {

    private SloMath() {}

    public static Double availabilityPercent(SloAggregate health) {
        long total = health.requests() + health.errors();
        if (total == 0) {
            return null;
        }
        return health.requests() * 100.0 / total;
    }

    public static Double errorBudgetRemainingPercent(Double availabilityPercent, double targetPercent) {
        if (availabilityPercent == null) {
            return null;
        }
        double allowedFailure = 100.0 - targetPercent;
        if (allowedFailure <= 0) {
            return 0.0;
        }
        double consumed = (100.0 - availabilityPercent) / allowedFailure;
        return Math.max(0.0, Math.min(100.0, (1.0 - consumed) * 100.0));
    }

    public static SloStatus availabilityStatus(Double availabilityPercent, double targetPercent) {
        if (availabilityPercent == null) {
            return SloStatus.NO_DATA;
        }
        if (availabilityPercent < targetPercent) {
            return SloStatus.BREACH;
        }
        Double remaining = errorBudgetRemainingPercent(availabilityPercent, targetPercent);
        if (remaining != null && remaining < 25.0) {
            return SloStatus.WARN;
        }
        return SloStatus.OK;
    }

    public static SloStatus latencyStatus(Integer p95Ms, int targetMs) {
        if (p95Ms == null) {
            return SloStatus.NO_DATA;
        }
        if (p95Ms > targetMs) {
            return SloStatus.BREACH;
        }
        if (p95Ms > targetMs * 0.8) {
            return SloStatus.WARN;
        }
        return SloStatus.OK;
    }

    public static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
