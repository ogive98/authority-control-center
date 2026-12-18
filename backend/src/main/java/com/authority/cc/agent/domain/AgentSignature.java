package com.authority.cc.agent.domain;

import com.authority.cc.shared.crypto.Hashing;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Message signé par l'agent : METHOD\npathWithQuery\ntimestampMs\nsha256hex(rawBody). */
public final class AgentSignature {

    private AgentSignature() {}

    public static String canonicalMessage(String method, String pathWithQuery, long timestampMs, byte[] rawBody) {
        String upper = method == null ? "" : method.toUpperCase(Locale.ROOT);
        String bodyHash = Hashing.sha256Hex(rawBody == null ? new byte[0] : rawBody);
        return upper + "\n" + (pathWithQuery == null ? "" : pathWithQuery) + "\n" + timestampMs + "\n" + bodyHash;
    }

    public static byte[] messageBytes(String method, String pathWithQuery, long timestampMs, byte[] rawBody) {
        return canonicalMessage(method, pathWithQuery, timestampMs, rawBody).getBytes(StandardCharsets.UTF_8);
    }
}
