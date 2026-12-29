package com.authority.cc.agent.domain;

import java.time.Instant;
import java.util.UUID;

public record AgentCertificate(
        UUID id,
        UUID installationId,
        String serialNumber,
        String subjectDn,
        String certificatePem,
        String fingerprintSha256,
        String status,
        Instant issuedAt,
        Instant expiresAt,
        Instant revokedAt,
        String revocationReason) {}
