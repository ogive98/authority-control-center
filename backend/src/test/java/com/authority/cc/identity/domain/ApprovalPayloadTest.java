package com.authority.cc.identity.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ApprovalPayloadTest {

    private static final UUID REQUESTER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final String TARGET = "22222222-2222-2222-2222-222222222222";

    @Test
    void hashIsDeterministicAndIndependentOfMapInsertionOrder() {
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("email", "new.admin@example.test");
        first.put("roles", List.of("ADMIN", "OPERATOR"));
        first.put("displayName", "New Admin");
        Map<String, Object> second = new LinkedHashMap<>();
        second.put("displayName", "New Admin");
        second.put("roles", List.of("ADMIN", "OPERATOR"));
        second.put("email", "new.admin@example.test");
        String a = ApprovalPayload.hash("OPERATOR_CREATE", "OPERATOR", null, REQUESTER, "motif valide de test", first);
        String b = ApprovalPayload.hash("OPERATOR_CREATE", "OPERATOR", null, REQUESTER, "motif valide de test", second);
        assertEquals(a, b);
        assertTrue(a.matches("[0-9a-f]{64}"));
    }

    @Test
    void hashBindsTypeTargetRequesterReasonAndParams() {
        Map<String, Object> params = Map.of("roles", List.of("ADMIN"));
        String base = ApprovalPayload.hash("OPERATOR_ROLES_CHANGE", "OPERATOR", TARGET, REQUESTER, "motif valide", params);
        assertNotEquals(
                base,
                ApprovalPayload.hash("OPERATOR_DISABLE", "OPERATOR", TARGET, REQUESTER, "motif valide", params));
        assertNotEquals(
                base,
                ApprovalPayload.hash(
                        "OPERATOR_ROLES_CHANGE", "OPERATOR", "other-target", REQUESTER, "motif valide", params));
        assertNotEquals(
                base,
                ApprovalPayload.hash(
                        "OPERATOR_ROLES_CHANGE",
                        "OPERATOR",
                        TARGET,
                        UUID.randomUUID(),
                        "motif valide",
                        params));
        assertNotEquals(
                base,
                ApprovalPayload.hash(
                        "OPERATOR_ROLES_CHANGE", "OPERATOR", TARGET, REQUESTER, "autre motif", params));
        assertNotEquals(
                base,
                ApprovalPayload.hash(
                        "OPERATOR_ROLES_CHANGE", "OPERATOR", TARGET, REQUESTER, "motif valide", Map.of("roles", List.of("AUDITOR"))));
    }

    @Test
    void canonicalPayloadContainsNoNullFreeAmbiguity() {
        Map<String, Object> canonical =
                ApprovalPayload.canonical("SIGNING_KEY_ROTATE", "SIGNING_KEY", null, REQUESTER, "motif valide", Map.of());
        assertTrue(canonical.containsKey("targetId"));
        assertEquals(null, canonical.get("targetId"));
        assertEquals("SIGNING_KEY_ROTATE", canonical.get("operationType"));
        assertEquals(REQUESTER.toString(), canonical.get("requestedBy"));
        assertEquals(Map.of(), canonical.get("params"));
    }
}
