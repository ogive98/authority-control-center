package com.authority.cc.releases.domain;

import com.authority.cc.editions.domain.EditionCodes;
import com.authority.cc.shared.crypto.CanonicalJson;
import com.authority.cc.shared.crypto.Ed25519Keys;
import com.authority.cc.shared.crypto.Hashing;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Validation et signature Ed25519 des manifestes de release (enveloppe v1, CC-ADR-013). */
public final class ReleaseManifests {

    public static final String CHANNEL_STABLE = "STABLE";
    public static final String CHANNEL_BETA = "BETA";
    public static final List<String> CHANNELS = List.of(CHANNEL_STABLE, CHANNEL_BETA);
    public static final List<String> PLATFORMS = List.of("WINDOWS", "LINUX", "MACOS", "ANY");
    public static final Pattern VERSION_PATTERN =
            Pattern.compile("^[0-9]{1,6}\\.[0-9]{1,6}\\.[0-9]{1,6}(?:-[0-9A-Za-z][0-9A-Za-z.-]{0,23})?$");
    public static final Pattern SHA256_PATTERN = Pattern.compile("^[0-9a-f]{64}$");
    public static final Pattern NAME_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._+-]{0,119}$");
    public static final int MAX_VERSION = 40;
    public static final int MAX_NOTES = 1000;
    public static final int MAX_URL = 500;
    public static final int MAX_ARTIFACTS = 20;
    public static final long MAX_SIZE_BYTES = 1_000_000_000_000L;
    public static final int MANIFEST_VERSION = 1;

    private ReleaseManifests() {}

    public record ArtifactDraft(String name, String sha256, Long sizeBytes, String platform, String url) {}

    public record Artifact(String name, String sha256, Long sizeBytes, String platform, String url) {}

    public record Draft(
            String editionCode,
            String version,
            String channel,
            String minSupportedVersion,
            String notes,
            List<Artifact> artifacts) {}

    public record Signed(Map<String, Object> document, String documentHash) {}

    public static Draft normalize(
            String rawEdition,
            String rawVersion,
            String rawChannel,
            String rawMinSupported,
            String rawNotes,
            List<ArtifactDraft> rawArtifacts) {
        String editionCode = null;
        if (rawEdition != null && !rawEdition.isBlank()) {
            editionCode = EditionCodes.normalize(rawEdition);
            if (!EditionCodes.isValid(editionCode)) {
                throw new IllegalArgumentException("editionCode must match [a-z][a-z0-9-]{1,29}");
            }
        }
        if (rawVersion == null || rawVersion.isBlank()) {
            throw new IllegalArgumentException("version is required");
        }
        String version = rawVersion.trim();
        if (version.length() > MAX_VERSION || !VERSION_PATTERN.matcher(version).matches()) {
            throw new IllegalArgumentException("version must be semver (ex. 1.2.3) of at most 40 characters");
        }
        String channel = normalizeChannelOrDefault(rawChannel);
        String minSupported = null;
        if (rawMinSupported != null && !rawMinSupported.isBlank()) {
            minSupported = rawMinSupported.trim();
            if (minSupported.length() > MAX_VERSION || !VERSION_PATTERN.matcher(minSupported).matches()) {
                throw new IllegalArgumentException("minSupportedVersion must be semver (ex. 1.2.3)");
            }
            if (compareCore(minSupported, version) > 0) {
                throw new IllegalArgumentException("minSupportedVersion must not exceed version");
            }
        }
        String notes = null;
        if (rawNotes != null && !rawNotes.isBlank()) {
            notes = rawNotes.trim();
            if (notes.length() > MAX_NOTES) {
                throw new IllegalArgumentException("notes must be at most 1000 characters");
            }
        }
        List<Artifact> artifacts = normalizeArtifacts(rawArtifacts);
        return new Draft(editionCode, version, channel, minSupported, notes, artifacts);
    }

    public static List<Artifact> normalizeArtifacts(List<ArtifactDraft> raw) {
        if (raw == null || raw.isEmpty()) {
            throw new IllegalArgumentException("At least one artifact is required");
        }
        if (raw.size() > MAX_ARTIFACTS) {
            throw new IllegalArgumentException("artifacts must contain at most 20 entries");
        }
        Set<String> names = new HashSet<>();
        List<Artifact> out = new ArrayList<>();
        for (ArtifactDraft draft : raw) {
            if (draft == null) {
                throw new IllegalArgumentException("Each artifact must be an object");
            }
            if (draft.name() == null || !NAME_PATTERN.matcher(draft.name().trim()).matches()) {
                throw new IllegalArgumentException(
                        "Artifact name must match [A-Za-z0-9][A-Za-z0-9._+-]{0,119}");
            }
            String name = draft.name().trim();
            if (!names.add(name.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("Duplicate artifact name: " + name);
            }
            if (draft.sha256() == null) {
                throw new IllegalArgumentException("Artifact sha256 is required");
            }
            String sha256 = draft.sha256().trim().toLowerCase(Locale.ROOT);
            if (!SHA256_PATTERN.matcher(sha256).matches()) {
                throw new IllegalArgumentException("Artifact sha256 must be 64 hexadecimal characters");
            }
            Long sizeBytes = draft.sizeBytes();
            if (sizeBytes != null && (sizeBytes < 0 || sizeBytes > MAX_SIZE_BYTES)) {
                throw new IllegalArgumentException("Artifact sizeBytes is out of range");
            }
            String platform = "ANY";
            if (draft.platform() != null && !draft.platform().isBlank()) {
                platform = draft.platform().trim().toUpperCase(Locale.ROOT);
                if (!PLATFORMS.contains(platform)) {
                    throw new IllegalArgumentException("Artifact platform must be WINDOWS, LINUX, MACOS or ANY");
                }
            }
            String url = null;
            if (draft.url() != null && !draft.url().isBlank()) {
                url = draft.url().trim();
                if (url.length() > MAX_URL
                        || !url.startsWith("https://")
                        || url.length() <= "https://".length()
                        || url.chars().anyMatch(Character::isWhitespace)) {
                    throw new IllegalArgumentException("Artifact url must be an https:// URL of at most 500 characters");
                }
            }
            out.add(new Artifact(name, sha256, sizeBytes, platform, url));
        }
        return out;
    }

    public static String normalizeChannelOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return CHANNEL_STABLE;
        }
        return normalizeChannel(raw);
    }

    public static String normalizeChannelOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return normalizeChannel(raw);
    }

    public static String normalizeChannel(String raw) {
        String channel = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
        if (!CHANNELS.contains(channel)) {
            throw new IllegalArgumentException("channel must be STABLE or BETA");
        }
        return channel;
    }

    static int compareCore(String left, String right) {
        int[] a = core(left);
        int[] b = core(right);
        for (int i = 0; i < 3; i++) {
            if (a[i] != b[i]) {
                return Integer.compare(a[i], b[i]);
            }
        }
        return 0;
    }

    private static int[] core(String version) {
        String base = version;
        int dash = base.indexOf('-');
        if (dash >= 0) {
            base = base.substring(0, dash);
        }
        String[] parts = base.split("\\.");
        return new int[] {Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2])};
    }

    public static Map<String, Object> payload(
            UUID manifestId,
            String editionCode,
            String version,
            String channel,
            String minSupportedVersion,
            String notes,
            List<Artifact> artifacts,
            Instant releasedAt,
            int manifestVersion) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("manifestId", manifestId.toString());
        payload.put("edition", editionCode == null ? "all" : editionCode);
        payload.put("version", version);
        payload.put("channel", channel);
        if (minSupportedVersion != null) {
            payload.put("minSupportedVersion", minSupportedVersion);
        }
        if (notes != null) {
            payload.put("notes", notes);
        }
        payload.put("releasedAt", releasedAt.toString());
        List<Map<String, Object>> artifactViews = new ArrayList<>();
        for (Artifact artifact : artifacts) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", artifact.name());
            item.put("sha256", artifact.sha256());
            item.put("platform", artifact.platform());
            if (artifact.sizeBytes() != null) {
                item.put("sizeBytes", artifact.sizeBytes());
            }
            if (artifact.url() != null) {
                item.put("url", artifact.url());
            }
            artifactViews.add(item);
        }
        payload.put("artifacts", artifactViews);
        payload.put("manifestVersion", manifestVersion);
        return payload;
    }

    public static Signed sign(Map<String, Object> payload, String keyId, PrivateKey privateKey) {
        String canonical = CanonicalJson.of(payload);
        byte[] signature = Ed25519Keys.sign(privateKey, canonical.getBytes(StandardCharsets.UTF_8));
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("v", 1);
        envelope.put("alg", "ed25519");
        envelope.put("keyId", keyId);
        envelope.put("payload", payload);
        envelope.put("signature", Base64.getUrlEncoder().withoutPadding().encodeToString(signature));
        return new Signed(envelope, Hashing.sha256Hex(canonical));
    }
}
