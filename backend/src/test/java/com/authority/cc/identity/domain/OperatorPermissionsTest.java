package com.authority.cc.identity.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OperatorPermissionsTest {

    private static OperatorPrincipal principal(OperatorRole... roles) {
        return new OperatorPrincipal(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "op@example.test",
                "Operator",
                Set.of(roles),
                false);
    }

    @Test
    void operatorHasReadAndWriteOnly() {
        assertEquals(Set.of("read", "write"), Set.copyOf(principal(OperatorRole.OPERATOR).permissions()));
    }

    @Test
    void adminHasReadWriteAdminAndAuditRead() {
        assertEquals(
                Set.of("read", "write", "admin", "audit.read"),
                Set.copyOf(principal(OperatorRole.ADMIN).permissions()));
    }

    @Test
    void auditorHasReadAndAuditReadOnly() {
        assertEquals(Set.of("read", "audit.read"), Set.copyOf(principal(OperatorRole.AUDITOR).permissions()));
    }

    @Test
    void rolesAreUnioned() {
        assertEquals(
                Set.of("read", "write", "audit.read"),
                Set.copyOf(principal(OperatorRole.OPERATOR, OperatorRole.AUDITOR).permissions()));
        assertEquals(
                Set.of("read", "write", "admin", "audit.read"),
                Set.copyOf(principal(OperatorRole.ADMIN, OperatorRole.AUDITOR).permissions()));
    }
}
