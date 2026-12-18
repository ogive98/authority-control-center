package com.authority.cc.customers.domain;

import java.time.Instant;
import java.util.UUID;

public record TenantReference(UUID id, UUID customerId, String name, Instant createdAt) {}
