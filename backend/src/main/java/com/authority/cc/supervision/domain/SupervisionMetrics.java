package com.authority.cc.supervision.domain;

/** Calculs de supervision (taux d'échec, arrondis) sans dépendance au framework. */
public final class SupervisionMetrics {

    private SupervisionMetrics() {}

    /** Taux d'échec en pourcentage sur les commandes terminées (SUCCEEDED + FAILED), arrondi à 0,1 ; null si aucune. */
    public static Double failureRatePercent(int succeeded, int failed) {
        int completed = succeeded + failed;
        if (completed <= 0) {
            return null;
        }
        return Math.round(failed * 1000.0 / completed) / 10.0;
    }

    public static Double round3(Double value) {
        if (value == null) {
            return null;
        }
        return Math.round(value * 1000.0) / 1000.0;
    }

    public static String severityRank(String severity) {
        return switch (severity == null ? "" : severity) {
            case "CRITICAL" -> "0";
            case "WARN" -> "1";
            default -> "2";
        };
    }
}
