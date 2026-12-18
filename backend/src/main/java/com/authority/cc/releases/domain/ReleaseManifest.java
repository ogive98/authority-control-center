package com.authority.cc.releases.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public record ReleaseManifest(
        UUID id,
        UUID operationId,
        String editionCode,
        String version,
        String channel,
        String minSupportedVersion,
        String notes,
        List<ReleaseManifests.Artifact> artifacts,
        int manifestVersion,
        String keyId,
        Map<String, Object> document,
        String documentHash,
        String status,
        Instant publishedAt,
        UUID publishedBy,
        Instant revokedAt,
        String revokedReason) {

    public boolean isRevoked() {
        return "REVOKED".equals(status);
    }
}
