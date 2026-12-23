package com.authority.cc.identity.domain;

import java.security.Principal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public record OperatorPrincipal(
        UUID operatorId,
        UUID sessionId,
        String email,
        String displayName,
        Set<OperatorRole> roles,
        boolean mustChangePassword)
        implements Principal {

    @Override
    public String getName() {
        return email;
    }

    public List<String> permissions() {
        LinkedHashSet<String> perms = new LinkedHashSet<>();
        perms.add("read");
        if (roles.contains(OperatorRole.OPERATOR) || roles.contains(OperatorRole.ADMIN)) {
            perms.add("write");
        }
        if (roles.contains(OperatorRole.ADMIN)) {
            perms.add("admin");
            perms.add("audit.read");
        }
        if (roles.contains(OperatorRole.AUDITOR)) {
            perms.add("audit.read");
        }
        return List.copyOf(new ArrayList<>(perms));
    }
}
