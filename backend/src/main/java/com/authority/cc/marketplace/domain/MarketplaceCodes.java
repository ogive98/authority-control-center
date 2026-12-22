package com.authority.cc.marketplace.domain;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Règles pures du Marketplace : codes, versions semver, compatibilité (CC-ADR-018). */
public final class MarketplaceCodes {

    public static final List<String> PUBLISHER_KINDS = List.of("OFFICIAL", "PARTNER");
    public static final List<String> CATEGORIES = List.of("MODULE", "EXTENSION", "CONNECTOR", "TEMPLATE", "COMPONENT");
    public static final List<String> PUBLISHER_STATUSES = List.of("ACTIVE", "SUSPENDED");
    public static final List<String> LISTING_STATUSES = List.of("DRAFT", "PUBLISHED", "WITHDRAWN");
    public static final List<String> VERSION_STATUSES = List.of("DRAFT", "PUBLISHED", "WITHDRAWN");
    public static final List<String> REVIEW_RESULTS = List.of("PASSED", "FAILED");
    public static final List<String> CERTIFICATION_DECISIONS = List.of("CERTIFIED", "REJECTED");
    public static final List<String> GRANT_STATUSES = List.of("ACTIVE", "REVOKED");
    public static final List<String> SECURITY_REVIEW_STATUSES = List.of("PENDING", "PASSED", "FAILED");
    public static final List<String> CERTIFICATION_STATUSES = List.of("PENDING", "CERTIFIED", "REJECTED");

    public static final Pattern CODE = Pattern.compile("^[a-z][a-z0-9-]{1,39}$");
    public static final Pattern NAME = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9 ._+()-]{0,119}$");
    public static final Pattern VERSION =
            Pattern.compile("^[0-9]{1,6}\\.[0-9]{1,6}\\.[0-9]{1,6}(?:-[0-9A-Za-z][0-9A-Za-z.-]{0,23})?$");
    public static final Pattern ARTIFACT = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._+-]{0,119}$");
    public static final Pattern SHA256 = Pattern.compile("^[0-9a-f]{64}$");
    public static final Pattern EMAIL = Pattern.compile("^[^@\\s]{1,64}@[^@\\s]{1,190}$");
    public static final long MAX_ARTIFACT_SIZE_BYTES = 1_000_000_000_000L;

    private MarketplaceCodes() {}

    public static boolean isValidCode(String code) {
        return code != null && CODE.matcher(code).matches();
    }

    public static boolean isValidName(String name) {
        return name != null && NAME.matcher(name).matches();
    }

    public static boolean isValidVersion(String version) {
        return version != null && VERSION.matcher(version).matches();
    }

    public static String normalizeHex(String raw) {
        return raw == null ? null : raw.trim().toLowerCase(Locale.ROOT);
    }

    /** Comparaison semver : numéro majeur.mineur.patch, puis préversion (absente = version finale supérieure). */
    public static int compareVersions(String left, String right) {
        String[] a = split(left);
        String[] b = split(right);
        String[] aCore = a[0].split("\\.");
        String[] bCore = b[0].split("\\.");
        for (int i = 0; i < 3; i++) {
            int cmp = Long.compare(Long.parseLong(aCore[i]), Long.parseLong(bCore[i]));
            if (cmp != 0) {
                return cmp;
            }
        }
        if (a.length == 1 && b.length == 1) {
            return 0;
        }
        if (a.length == 1) {
            return 1;
        }
        if (b.length == 1) {
            return -1;
        }
        String[] ap = a[1].split("\\.");
        String[] bp = b[1].split("\\.");
        for (int i = 0; i < Math.max(ap.length, bp.length); i++) {
            if (i >= ap.length) {
                return -1;
            }
            if (i >= bp.length) {
                return 1;
            }
            int cmp = compareIdentifier(ap[i], bp[i]);
            if (cmp != 0) {
                return cmp;
            }
        }
        return 0;
    }

    public static boolean isCompatible(String minAppVersion, String maxAppVersion, String appVersion) {
        if (compareVersions(appVersion, minAppVersion) < 0) {
            return false;
        }
        return maxAppVersion == null || compareVersions(appVersion, maxAppVersion) <= 0;
    }

    private static String[] split(String version) {
        int dash = version.indexOf('-');
        if (dash < 0) {
            return new String[] {version};
        }
        return new String[] {version.substring(0, dash), version.substring(dash + 1)};
    }

    private static int compareIdentifier(String left, String right) {
        boolean leftNumeric = left.chars().allMatch(Character::isDigit);
        boolean rightNumeric = right.chars().allMatch(Character::isDigit);
        if (leftNumeric && rightNumeric) {
            return Long.compare(Long.parseLong(left), Long.parseLong(right));
        }
        if (leftNumeric != rightNumeric) {
            return leftNumeric ? -1 : 1;
        }
        return left.compareTo(right);
    }
}
