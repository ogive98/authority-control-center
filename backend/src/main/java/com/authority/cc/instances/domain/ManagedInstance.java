package com.authority.cc.instances.domain;

import java.time.Instant;
import java.util.UUID;

public record ManagedInstance(
        UUID id,
        UUID customerId,
        UUID tenantId,
        String name,
        String editionCode,
        String environment,
        String status,
        Instant createdAt,
        Instant updatedAt) {}
