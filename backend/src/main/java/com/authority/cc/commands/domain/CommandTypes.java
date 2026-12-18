package com.authority.cc.commands.domain;

import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Allowlist fermée des types de commandes et validation stricte de leurs paramètres. */
public final class CommandTypes {

    public static final String HEALTH_CHECK = "HEALTH_CHECK";
    public static final String SYNC_NOW = "SYNC_NOW";
    public static final String COLLECT_TELEMETRY = "COLLECT_TELEMETRY";
    public static final List<String> ALLOWLIST = List.of(HEALTH_CHECK, SYNC_NOW, COLLECT_TELEMETRY);
    public static final int SCHEMA_VERSION = 1;

    private static final Set<String> SYNC_SCOPES = Set.of("ALL", "LICENSE", "ENTITLEMENTS");
    private static final Set<String> TERMINAL = Set.of("SUCCEEDED", "FAILED", "EXPIRED", "CANCELLED");

    private CommandTypes() {}

    public static String requireAllowed(String raw) {
        String type = raw == null ? "" : raw.trim();
        if (!ALLOWLIST.contains(type)) {
            throw new IllegalArgumentException("Command type is not allowlisted: " + raw);
        }
        return type;
    }

    public static Map<String, Object> normalizeParameters(String type, Map<String, Object> raw) {
        String allowed = requireAllowed(type);
        Map<String, Object> params = new TreeMap<>();
        if (raw != null) {
            for (Map.Entry<String, Object> entry : raw.entrySet()) {
                if (entry.getKey() == null) {
                    throw new IllegalArgumentException("Parameter names must be non-null");
                }
                if (entry.getValue() != null) {
                    params.put(entry.getKey(), entry.getValue());
                }
            }
        }
        switch (allowed) {
            case HEALTH_CHECK -> {
                if (!params.isEmpty()) {
                    throw new IllegalArgumentException("HEALTH_CHECK takes no parameters");
                }
            }
            case SYNC_NOW -> {
                Object scope = params.remove("scope");
                rejectUnknown(params, "SYNC_NOW");
                if (scope != null) {
                    if (!(scope instanceof String s) || !SYNC_SCOPES.contains(s)) {
                        throw new IllegalArgumentException("scope must be ALL, LICENSE or ENTITLEMENTS");
                    }
                    params.put("scope", s);
                }
            }
            case COLLECT_TELEMETRY -> {
                Object includeMetrics = params.remove("includeMetrics");
                rejectUnknown(params, "COLLECT_TELEMETRY");
                if (includeMetrics != null) {
                    if (!(includeMetrics instanceof Boolean)) {
                        throw new IllegalArgumentException("includeMetrics must be a boolean");
                    }
                    params.put("includeMetrics", includeMetrics);
                }
            }
            default -> throw new IllegalArgumentException("Command type is not allowlisted: " + type);
        }
        return Collections.unmodifiableMap(params);
    }

    private static void rejectUnknown(Map<String, Object> params, String type) {
        if (!params.isEmpty()) {
            throw new IllegalArgumentException("Unknown " + type + " parameter: " + params.keySet());
        }
    }

    public static boolean isTerminal(String status) {
        return TERMINAL.contains(status);
    }

    public static String effectiveStatus(String status, Instant expiresAt, Instant now) {
        if (("ISSUED".equals(status) || "DELIVERED".equals(status)) && expiresAt != null && !expiresAt.isAfter(now)) {
            return "EXPIRED";
        }
        return status;
    }
}
