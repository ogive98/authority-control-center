package com.authority.cc.shared.audit;

import com.authority.cc.shared.crypto.Hashing;
import java.time.Instant;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

public final class AuditHasher {

    public static final String GENESIS = "0000000000000000000000000000000000000000000000000000000000000000";

    private AuditHasher() {}

    public static String canonicalMetadata(Map<String, String> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return "{}";
        }
        TreeMap<String, String> sorted = new TreeMap<>(metadata);
        StringBuilder out = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            if (!first) {
                out.append(',');
            }
            first = false;
            appendJsonString(out, entry.getKey());
            out.append(':');
            appendJsonString(out, entry.getValue());
        }
        return out.append('}').toString();
    }

    public static String hash(
            String prevHash,
            UUID id,
            Instant occurredAt,
            String actorType,
            String actorId,
            String action,
            String targetType,
            String targetId,
            String canonicalMetadata,
            String correlationId) {
        String input = String.join(
                "\n",
                nvl(prevHash),
                id.toString(),
                occurredAt.toString(),
                nvl(actorType),
                nvl(actorId),
                nvl(action),
                nvl(targetType),
                nvl(targetId),
                canonicalMetadata == null ? "{}" : canonicalMetadata,
                nvl(correlationId));
        return Hashing.sha256Hex(input);
    }

    private static void appendJsonString(StringBuilder out, String value) {
        out.append('"');
        if (value != null) {
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                switch (c) {
                    case '"' -> out.append("\\\"");
                    case '\\' -> out.append("\\\\");
                    case '\n' -> out.append("\\n");
                    case '\r' -> out.append("\\r");
                    case '\t' -> out.append("\\t");
                    case '\b' -> out.append("\\b");
                    case '\f' -> out.append("\\f");
                    default -> {
                        if (c < 0x20) {
                            out.append(String.format("\\u%04x", (int) c));
                        } else {
                            out.append(c);
                        }
                    }
                }
            }
        }
        out.append('"');
    }

    private static String nvl(String value) {
        return value == null ? "" : value;
    }
}
