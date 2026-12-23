package com.authority.cc.identity.domain;

import com.authority.cc.shared.crypto.CanonicalJson;
import com.authority.cc.shared.crypto.Hashing;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Empreinte canonique d'une demande soumise au double contrôle — paramètres non secrets uniquement. */
public final class ApprovalPayload {

    private ApprovalPayload() {}

    public static String hash(
            String operationType,
            String targetType,
            String targetId,
            UUID requestedBy,
            String reason,
            Map<String, Object> params) {
        return Hashing.sha256Hex(CanonicalJson.of(canonical(operationType, targetType, targetId, requestedBy, reason, params)));
    }

    public static Map<String, Object> canonical(
            String operationType,
            String targetType,
            String targetId,
            UUID requestedBy,
            String reason,
            Map<String, Object> params) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("operationType", operationType);
        payload.put("targetType", targetType);
        payload.put("targetId", targetId);
        payload.put("requestedBy", requestedBy == null ? null : requestedBy.toString());
        payload.put("reason", reason);
        payload.put("params", params == null ? Map.of() : params);
        return payload;
    }
}
