package com.authority.cc.editions.domain;

import java.time.Instant;

public record Edition(
        String code, String label, String description, String status, int sortOrder, Instant createdAt) {

    public boolean isActive() {
        return "ACTIVE".equals(status);
    }
}
