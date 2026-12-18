package com.authority.cc.customers.domain;

import java.time.Instant;
import java.util.UUID;

public record PlatformCustomer(
        UUID id, String name, String contactEmail, String status, Instant createdAt) {}
