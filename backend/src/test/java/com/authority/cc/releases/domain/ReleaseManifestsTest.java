package com.authority.cc.releases.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.authority.cc.releases.domain.ReleaseManifests.Artifact;
import com.authority.cc.releases.domain.ReleaseManifests.ArtifactDraft;
import com.authority.cc.shared.crypto.CanonicalJson;
import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.crypto.Hashing;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ReleaseManifestsTest {

    private static final String HASH =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    private static ArtifactDraft draft(String name, String sha256, Long size, String platform, String url) {
        return new ArtifactDraft(name, sha256, size, platform, url);
    }

    @Test
    void normalizesValidManifestWithDefaults() {
        ReleaseManifests.Draft normalized = ReleaseManifests.normalize(
                " PRO ",
                " 2.0.0 ",
                null,
                null,
                "  Notes de version ",
                List.of(draft("AuthorityPro-Setup.exe", HASH.toUpperCase(), 1024L, null, " https://example.test/dl ")));
        assertEquals("pro", normalized.editionCode());
        assertEquals("2.0.0", normalized.version());
        assertEquals("STABLE", normalized.channel());
        assertNull(normalized.minSupportedVersion());
        assertEquals("Notes de version", normalized.notes());
        Artifact artifact = normalized.artifacts().get(0);
        assertEquals("AuthorityPro-Setup.exe", artifact.name());
        assertEquals(HASH, artifact.sha256());
        assertEquals(1024L, artifact.sizeBytes());
        assertEquals("ANY", artifact.platform());
        assertEquals("https://example.test/dl", artifact.url());
    }

    @Test
    void allowsAllEditionsAndBetaChannel() {
        ReleaseManifests.Draft normalized = ReleaseManifests.normalize(
                null, "1.0.15-beta.1", "beta", "1.0.0", null, List.of(draft("a.bin", HASH, null, "linux", null)));
        assertNull(normalized.editionCode());
        assertEquals("BETA", normalized.channel());
        assertEquals("1.0.0", normalized.minSupportedVersion());
        assertEquals("LINUX", normalized.artifacts().get(0).platform());
        assertNull(normalized.artifacts().get(0).sizeBytes());
        assertNull(normalized.artifacts().get(0).url());
    }

    @Test
    void rejectsInvalidVersionChannelEdition() {
        List<ArtifactDraft> artifacts = List.of(draft("a.bin", HASH, null, null, null));
        for (String version : List.of("1.0", "v1.0.0", "1.0.0-", "latest", "")) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> ReleaseManifests.normalize(null, version, null, null, null, artifacts),
                    "expected rejection for version " + version);
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> ReleaseManifests.normalize(null, "1.0.0", "NIGHTLY", null, null, artifacts));
        assertThrows(
                IllegalArgumentException.class,
                () -> ReleaseManifests.normalize("Pro!", "1.0.0", null, null, null, artifacts));
        assertThrows(
                IllegalArgumentException.class,
                () -> ReleaseManifests.normalize(null, "1.0.0", null, null, "x".repeat(1001), artifacts));
    }

    @Test
    void rejectsMinSupportedVersionGreaterThanVersion() {
        List<ArtifactDraft> artifacts = List.of(draft("a.bin", HASH, null, null, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> ReleaseManifests.normalize(null, "1.9.9", null, "2.0.0", null, artifacts));
        assertThrows(
                IllegalArgumentException.class,
                () -> ReleaseManifests.normalize(null, "1.2.3", null, "1.2.4", null, artifacts));
        ReleaseManifests.Draft equal =
                ReleaseManifests.normalize(null, "1.2.3-beta.1", null, "1.2.3", null, artifacts);
        assertEquals("1.2.3", equal.minSupportedVersion());
    }

    @Test
    void rejectsInvalidArtifacts() {
        assertThrows(
                IllegalArgumentException.class,
                () -> ReleaseManifests.normalize(null, "1.0.0", null, null, null, List.of()));
        assertThrows(
                IllegalArgumentException.class,
                () -> ReleaseManifests.normalize(null, "1.0.0", null, null, null, null));
        List<ArtifactDraft> tooMany = new ArrayList<>();
        for (int i = 0; i < 21; i++) {
            tooMany.add(draft("artifact" + i + ".bin", HASH, null, null, null));
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> ReleaseManifests.normalize(null, "1.0.0", null, null, null, tooMany));
        assertThrows(
                IllegalArgumentException.class,
                () -> ReleaseManifests.normalize(
                        null, "1.0.0", null, null, null,
                        List.of(draft("a.bin", HASH, null, null, null), draft("A.BIN", HASH, null, null, null))));
        assertThrows(
                IllegalArgumentException.class,
                () -> ReleaseManifests.normalize(
                        null, "1.0.0", null, null, null, List.of(draft("a.bin", "abc123", null, null, null))));
        assertThrows(
                IllegalArgumentException.class,
                () -> ReleaseManifests.normalize(
                        null, "1.0.0", null, null, null, List.of(draft("a.bin", HASH + "0", null, null, null))));
        assertThrows(
                IllegalArgumentException.class,
                () -> ReleaseManifests.normalize(
                        null, "1.0.0", null, null, null, List.of(draft("a/b.exe", HASH, null, null, null))));
        assertThrows(
                IllegalArgumentException.class,
                () -> ReleaseManifests.normalize(
                        null, "1.0.0", null, null, null, List.of(draft("a.bin", HASH, null, "SOLARIS", null))));
        assertThrows(
                IllegalArgumentException.class,
                () -> ReleaseManifests.normalize(
                        null, "1.0.0", null, null, null, List.of(draft("a.bin", HASH, null, null, "http://x.test/a"))));
        assertThrows(
                IllegalArgumentException.class,
                () -> ReleaseManifests.normalize(
                        null, "1.0.0", null, null, null, List.of(draft("a.bin", HASH, null, null, "https://"))));
        assertThrows(
                IllegalArgumentException.class,
                () -> ReleaseManifests.normalize(
                        null, "1.0.0", null, null, null,
                        List.of(draft("a.bin", HASH, null, null, "https://x.test/a b"))));
        assertThrows(
                IllegalArgumentException.class,
                () -> ReleaseManifests.normalize(
                        null, "1.0.0", null, null, null, List.of(draft("a.bin", HASH, -1L, null, null))));
        assertThrows(
                IllegalArgumentException.class,
                () -> ReleaseManifests.normalize(
                        null, "1.0.0", null, null, null, List.of(draft("a.bin", HASH, 1_000_000_000_001L, null, null))));
    }

    @Test
    void payloadContainsContractFieldsOnly() {
        UUID manifestId = UUID.randomUUID();
        List<Artifact> artifacts = List.of(
                new Artifact("a.bin", HASH, 10L, "WINDOWS", "https://x.test/a"),
                new Artifact("b.bin", HASH, null, "ANY", null));
        Map<String, Object> full = ReleaseManifests.payload(
                manifestId,
                "pro",
                "1.2.3",
                "STABLE",
                "1.0.0",
                "notes",
                artifacts,
                Instant.parse("2026-12-18T10:00:00Z"),
                1);
        assertEquals(
                Set.of(
                        "manifestId",
                        "edition",
                        "version",
                        "channel",
                        "minSupportedVersion",
                        "notes",
                        "releasedAt",
                        "artifacts",
                        "manifestVersion"),
                full.keySet());
        assertEquals(manifestId.toString(), full.get("manifestId"));
        assertEquals("pro", full.get("edition"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) full.get("artifacts");
        assertEquals(Set.of("name", "sha256", "platform", "sizeBytes", "url"), items.get(0).keySet());
        assertEquals(Set.of("name", "sha256", "platform"), items.get(1).keySet());

        Map<String, Object> minimal = ReleaseManifests.payload(
                manifestId,
                null,
                "1.0.0",
                "BETA",
                null,
                null,
                List.of(new Artifact("a.bin", HASH, null, "ANY", null)),
                Instant.parse("2026-12-18T10:00:00Z"),
                1);
        assertEquals(
                Set.of("manifestId", "edition", "version", "channel", "releasedAt", "artifacts", "manifestVersion"),
                minimal.keySet());
        assertEquals("all", minimal.get("edition"));
    }

    @Test
    void signsManifestEnvelopeVerifiably() {
        KeyPair pair = Ed25519Keys.generate();
        Map<String, Object> payload = ReleaseManifests.payload(
                UUID.randomUUID(),
                null,
                "1.0.15",
                "STABLE",
                "1.0.0",
                "Correctif",
                List.of(new Artifact("a.bin", HASH, 42L, "WINDOWS", null)),
                Instant.parse("2026-12-18T10:00:00Z"),
                1);
        ReleaseManifests.Signed signed = ReleaseManifests.sign(payload, "lic-test", pair.getPrivate());

        Map<String, Object> envelope = signed.document();
        assertEquals(1, envelope.get("v"));
        assertEquals("ed25519", envelope.get("alg"));
        assertEquals("lic-test", envelope.get("keyId"));
        byte[] signatureBytes = Base64.getUrlDecoder().decode((String) envelope.get("signature"));
        byte[] canonicalPayload = CanonicalJson.of(payload).getBytes(StandardCharsets.UTF_8);
        assertTrue(Ed25519Keys.verify(pair.getPublic(), canonicalPayload, signatureBytes));
        assertFalse(Ed25519Keys.verify(pair.getPublic(), "{}".getBytes(StandardCharsets.UTF_8), signatureBytes));
        assertEquals(Hashing.sha256Hex(CanonicalJson.of(payload)), signed.documentHash());
    }
}
