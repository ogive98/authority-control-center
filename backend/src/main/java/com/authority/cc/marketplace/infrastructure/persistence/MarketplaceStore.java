package com.authority.cc.marketplace.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class MarketplaceStore {

    private static final String PUBLISHER_COLUMNS =
            "id, code, name, kind, contact_email, status, created_at, created_by, suspended_at, suspended_reason";

    private static final String LISTING_COLUMNS =
            "l.id, l.publisher_id, p.code as publisher_code, p.name as publisher_name, p.status as publisher_status,"
                    + " p.kind as publisher_kind, l.code, l.name, l.category, l.summary, l.edition_code, l.status,"
                    + " l.created_at, l.created_by, l.published_at, l.withdrawn_at, l.withdrawn_reason";
    private static final String LISTING_FROM =
            " from cc_marketplace_listing l join cc_marketplace_publisher p on p.id = l.publisher_id";

    private static final String VERSION_COLUMNS =
            "id, listing_id, version, min_app_version, max_app_version, artifact_name, artifact_sha256,"
                    + " artifact_size_bytes, release_notes, security_review_status, security_review_note,"
                    + " security_reviewed_at, security_reviewed_by, certification_status, certification_note,"
                    + " certified_at, certified_by, status, created_at, created_by, published_at, withdrawn_at,"
                    + " withdrawn_reason, document::text as document, document_hash, key_id";

    private static final String GRANT_COLUMNS =
            "g.id, g.listing_id, l.code as listing_code, l.name as listing_name, g.customer_id, g.instance_id,"
                    + " g.plan_id, g.status, g.granted_at, g.granted_by, g.expires_at, g.revoked_at, g.revoked_reason";
    private static final String GRANT_FROM =
            " from cc_marketplace_grant g join cc_marketplace_listing l on l.id = g.listing_id";

    private final JdbcClient jdbc;

    public MarketplaceStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---- Éditeurs ----

    public void insertPublisher(PublisherRow row) {
        jdbc.sql("""
                insert into cc_marketplace_publisher
                  (id, code, name, kind, contact_email, status, created_at, created_by, suspended_at, suspended_reason)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)
                .params(
                        row.id(),
                        row.code(),
                        row.name(),
                        row.kind(),
                        row.contactEmail(),
                        row.status(),
                        Timestamp.from(row.createdAt()),
                        row.createdBy(),
                        ts(row.suspendedAt()),
                        row.suspendedReason())
                .update();
    }

    public Optional<PublisherRow> findPublisherById(UUID id) {
        return jdbc.sql("select " + PUBLISHER_COLUMNS + " from cc_marketplace_publisher where id = ?")
                .param(id)
                .query(MarketplaceStore::mapPublisher)
                .optional();
    }

    public boolean publisherCodeExists(String code) {
        return jdbc.sql("select exists(select 1 from cc_marketplace_publisher where code = ?)")
                .param(code)
                .query(Boolean.class)
                .single();
    }

    public List<PublisherRow> listPublishers(Instant cursorAt, UUID cursorId, int limit) {
        if (cursorAt == null) {
            return jdbc.sql("select " + PUBLISHER_COLUMNS
                            + " from cc_marketplace_publisher order by created_at desc, id desc limit ?")
                    .param(limit)
                    .query(MarketplaceStore::mapPublisher)
                    .list();
        }
        return jdbc.sql("select " + PUBLISHER_COLUMNS
                        + " from cc_marketplace_publisher where (created_at, id) < (?, ?)"
                        + " order by created_at desc, id desc limit ?")
                .params(Timestamp.from(cursorAt), cursorId, limit)
                .query(MarketplaceStore::mapPublisher)
                .list();
    }

    public int updatePublisherStatus(UUID id, String fromStatus, String toStatus, Instant at, String reason) {
        if ("SUSPENDED".equals(toStatus)) {
            return jdbc.sql("""
                    update cc_marketplace_publisher set status = ?, suspended_at = ?, suspended_reason = ?
                    where id = ? and status = ?
                    """)
                    .params(toStatus, Timestamp.from(at), reason, id, fromStatus)
                    .update();
        }
        return jdbc.sql("""
                update cc_marketplace_publisher set status = ?, suspended_at = null, suspended_reason = null
                where id = ? and status = ?
                """)
                .params(toStatus, id, fromStatus)
                .update();
    }

    // ---- Fiches ----

    public void insertListing(ListingWrite write) {
        jdbc.sql("""
                insert into cc_marketplace_listing
                  (id, publisher_id, code, name, category, summary, edition_code, status, created_at, created_by)
                values (?, ?, ?, ?, ?, ?, ?, 'DRAFT', ?, ?)
                """)
                .params(
                        write.id(),
                        write.publisherId(),
                        write.code(),
                        write.name(),
                        write.category(),
                        write.summary(),
                        write.editionCode(),
                        Timestamp.from(write.createdAt()),
                        write.createdBy())
                .update();
    }

    public Optional<ListingRow> findListingById(UUID id) {
        return jdbc.sql("select " + LISTING_COLUMNS + LISTING_FROM + " where l.id = ?")
                .param(id)
                .query(MarketplaceStore::mapListing)
                .optional();
    }

    public boolean listingCodeExists(String code) {
        return jdbc.sql("select exists(select 1 from cc_marketplace_listing where code = ?)")
                .param(code)
                .query(Boolean.class)
                .single();
    }

    public List<ListingRow> listListings(
            String category,
            String status,
            UUID publisherId,
            String editionCode,
            Instant cursorAt,
            UUID cursorId,
            int limit) {
        StringBuilder sql = new StringBuilder("select " + LISTING_COLUMNS + LISTING_FROM + " where 1 = 1");
        java.util.List<Object> params = new java.util.ArrayList<>();
        if (category != null) {
            sql.append(" and l.category = ?");
            params.add(category);
        }
        if (status != null) {
            sql.append(" and l.status = ?");
            params.add(status);
        }
        if (publisherId != null) {
            sql.append(" and l.publisher_id = ?");
            params.add(publisherId);
        }
        if (editionCode != null) {
            sql.append(" and (l.edition_code = ? or l.edition_code is null)");
            params.add(editionCode);
        }
        if (cursorAt != null) {
            sql.append(" and (l.created_at, l.id) < (?, ?)");
            params.add(Timestamp.from(cursorAt));
            params.add(cursorId);
        }
        sql.append(" order by l.created_at desc, l.id desc limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString()).params(params).query(MarketplaceStore::mapListing).list();
    }

    public int markListingPublished(UUID id, Instant at) {
        return jdbc.sql("""
                update cc_marketplace_listing set status = 'PUBLISHED', published_at = ?
                where id = ? and status = 'DRAFT'
                """)
                .params(Timestamp.from(at), id)
                .update();
    }

    public int withdrawListing(UUID id, Instant at, String reason) {
        return jdbc.sql("""
                update cc_marketplace_listing set status = 'WITHDRAWN', withdrawn_at = ?, withdrawn_reason = ?
                where id = ? and status in ('DRAFT', 'PUBLISHED')
                """)
                .params(Timestamp.from(at), reason, id)
                .update();
    }

    // ---- Versions ----

    public void insertVersion(VersionWrite write) {
        jdbc.sql("""
                insert into cc_marketplace_version
                  (id, listing_id, version, min_app_version, max_app_version, artifact_name, artifact_sha256,
                   artifact_size_bytes, release_notes, status, created_at, created_by)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, 'DRAFT', ?, ?)
                """)
                .params(
                        write.id(),
                        write.listingId(),
                        write.version(),
                        write.minAppVersion(),
                        write.maxAppVersion(),
                        write.artifactName(),
                        write.artifactSha256(),
                        write.artifactSizeBytes(),
                        write.releaseNotes(),
                        Timestamp.from(write.createdAt()),
                        write.createdBy())
                .update();
    }

    public Optional<VersionRow> findVersionById(UUID id) {
        return jdbc.sql("select " + VERSION_COLUMNS + " from cc_marketplace_version where id = ?")
                .param(id)
                .query(MarketplaceStore::mapVersion)
                .optional();
    }

    public boolean versionExists(UUID listingId, String version) {
        return jdbc.sql("select exists(select 1 from cc_marketplace_version where listing_id = ? and version = ?)")
                .params(listingId, version)
                .query(Boolean.class)
                .single();
    }

    public List<VersionRow> listVersions(UUID listingId, int limit) {
        return jdbc.sql("select " + VERSION_COLUMNS
                        + " from cc_marketplace_version where listing_id = ?"
                        + " order by created_at desc, id desc limit ?")
                .params(listingId, limit)
                .query(MarketplaceStore::mapVersion)
                .list();
    }

    public int markSecurityReviewed(UUID id, String result, String note, Instant at, UUID by) {
        return jdbc.sql("""
                update cc_marketplace_version
                set security_review_status = ?, security_review_note = ?, security_reviewed_at = ?, security_reviewed_by = ?
                where id = ? and status = 'DRAFT' and security_review_status = 'PENDING'
                """)
                .params(result, note, Timestamp.from(at), by, id)
                .update();
    }

    public int markCertified(UUID id, String decision, String note, Instant at, UUID by) {
        return jdbc.sql("""
                update cc_marketplace_version
                set certification_status = ?, certification_note = ?, certified_at = ?, certified_by = ?
                where id = ? and status = 'DRAFT' and certification_status = 'PENDING'
                """)
                .params(decision, note, Timestamp.from(at), by, id)
                .update();
    }

    public int markVersionPublished(UUID id, String keyId, String documentJson, String documentHash, Instant at) {
        return jdbc.sql("""
                update cc_marketplace_version
                set status = 'PUBLISHED', key_id = ?, document = ?::jsonb, document_hash = ?, published_at = ?
                where id = ? and status = 'DRAFT' and certification_status = 'CERTIFIED' and security_review_status = 'PASSED'
                """)
                .params(keyId, documentJson, documentHash, Timestamp.from(at), id)
                .update();
    }

    public int markVersionWithdrawn(UUID id, Instant at, String reason) {
        return jdbc.sql("""
                update cc_marketplace_version
                set status = 'WITHDRAWN', withdrawn_at = ?, withdrawn_reason = ?
                where id = ? and status = 'PUBLISHED'
                """)
                .params(Timestamp.from(at), reason, id)
                .update();
    }

    // ---- Catalogue (opérateur et agent) ----

    public List<CatalogRow> listCatalog(
            String editionCode,
            String category,
            UUID publisherId,
            Instant cursorAt,
            UUID cursorId,
            int limit) {
        StringBuilder sql = new StringBuilder("select " + LISTING_COLUMNS + ", v.version as v_version,"
                + " v.min_app_version as v_min_app_version, v.max_app_version as v_max_app_version,"
                + " v.artifact_name as v_artifact_name, v.artifact_sha256 as v_artifact_sha256,"
                + " v.artifact_size_bytes as v_artifact_size_bytes, v.release_notes as v_release_notes,"
                + " v.status as v_status, v.published_at as v_published_at, v.key_id as v_key_id,"
                + " v.document_hash as v_document_hash, v.document::text as v_document, v.id as v_id"
                + LISTING_FROM
                + " join lateral (select iv.id, iv.version, iv.min_app_version, iv.max_app_version,"
                + " iv.artifact_name, iv.artifact_sha256, iv.artifact_size_bytes, iv.release_notes, iv.status,"
                + " iv.published_at, iv.key_id, iv.document_hash, iv.document"
                + " from cc_marketplace_version iv where iv.listing_id = l.id"
                + " and iv.status = 'PUBLISHED' order by iv.published_at desc, iv.id desc limit 1) v on true"
                + " where l.status = 'PUBLISHED' and p.status = 'ACTIVE'");
        java.util.List<Object> params = new java.util.ArrayList<>();
        if (editionCode != null) {
            sql.append(" and (l.edition_code = ? or l.edition_code is null)");
            params.add(editionCode);
        }
        if (category != null) {
            sql.append(" and l.category = ?");
            params.add(category);
        }
        if (publisherId != null) {
            sql.append(" and l.publisher_id = ?");
            params.add(publisherId);
        }
        if (cursorAt != null) {
            sql.append(" and (l.published_at, l.id) < (?, ?)");
            params.add(Timestamp.from(cursorAt));
            params.add(cursorId);
        }
        sql.append(" order by l.published_at desc, l.id desc limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString()).params(params).query(MarketplaceStore::mapCatalog).list();
    }

    /** Versions publiées d'un client (ou d'une instance) disposant d'un droit ACTIF non expiré. */
    public List<AgentCatalogRow> listGrantedPublished(
            UUID customerId, UUID instanceId, String editionCode, String category, Instant now, int limit) {
        StringBuilder sql = new StringBuilder("select " + LISTING_COLUMNS + ", v.id as v_id, v.version as v_version,"
                + " v.min_app_version as v_min_app_version, v.max_app_version as v_max_app_version,"
                + " v.artifact_name as v_artifact_name, v.artifact_sha256 as v_artifact_sha256,"
                + " v.artifact_size_bytes as v_artifact_size_bytes, v.release_notes as v_release_notes,"
                + " v.status as v_status, v.published_at as v_published_at, v.key_id as v_key_id,"
                + " v.document_hash as v_document_hash, v.document::text as v_document"
                + LISTING_FROM
                + " join cc_marketplace_version v on v.listing_id = l.id and v.status = 'PUBLISHED'"
                + " where l.status = 'PUBLISHED' and p.status = 'ACTIVE'"
                + " and (l.edition_code = ? or l.edition_code is null)"
                + " and exists (select 1 from cc_marketplace_grant g where g.listing_id = l.id"
                + " and g.status = 'ACTIVE' and g.customer_id = ? and (g.instance_id is null or g.instance_id = ?)"
                + " and (g.expires_at is null or g.expires_at > ?))");
        java.util.List<Object> params = new java.util.ArrayList<>();
        params.add(editionCode);
        params.add(customerId);
        params.add(instanceId);
        params.add(Timestamp.from(now));
        if (category != null) {
            sql.append(" and l.category = ?");
            params.add(category);
        }
        sql.append(" order by l.code asc, v.published_at desc, v.id desc limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString()).params(params).query(MarketplaceStore::mapAgentCatalog).list();
    }

    // ---- Droits commerciaux ----

    public void insertGrant(GrantWrite write) {
        jdbc.sql("""
                insert into cc_marketplace_grant
                  (id, listing_id, customer_id, instance_id, plan_id, status, granted_at, granted_by, expires_at)
                values (?, ?, ?, ?, ?, 'ACTIVE', ?, ?, ?)
                """)
                .params(
                        write.id(),
                        write.listingId(),
                        write.customerId(),
                        write.instanceId(),
                        write.planId(),
                        Timestamp.from(write.grantedAt()),
                        write.grantedBy(),
                        ts(write.expiresAt()))
                .update();
    }

    public Optional<GrantRow> findGrantById(UUID id) {
        return jdbc.sql("select " + GRANT_COLUMNS + GRANT_FROM + " where g.id = ?")
                .param(id)
                .query(MarketplaceStore::mapGrant)
                .optional();
    }

    public boolean activeGrantExists(UUID listingId, UUID customerId, UUID instanceId) {
        return jdbc.sql("""
                select exists(select 1 from cc_marketplace_grant
                where listing_id = ? and customer_id = ? and instance_id is not distinct from ? and status = 'ACTIVE')
                """)
                .params(listingId, customerId, instanceId)
                .query(Boolean.class)
                .single();
    }

    public List<GrantRow> listGrants(
            UUID customerId, UUID listingId, String status, Instant cursorAt, UUID cursorId, int limit) {
        StringBuilder sql = new StringBuilder("select " + GRANT_COLUMNS + GRANT_FROM + " where 1 = 1");
        java.util.List<Object> params = new java.util.ArrayList<>();
        if (customerId != null) {
            sql.append(" and g.customer_id = ?");
            params.add(customerId);
        }
        if (listingId != null) {
            sql.append(" and g.listing_id = ?");
            params.add(listingId);
        }
        if (status != null) {
            sql.append(" and g.status = ?");
            params.add(status);
        }
        if (cursorAt != null) {
            sql.append(" and (g.granted_at, g.id) < (?, ?)");
            params.add(Timestamp.from(cursorAt));
            params.add(cursorId);
        }
        sql.append(" order by g.granted_at desc, g.id desc limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString()).params(params).query(MarketplaceStore::mapGrant).list();
    }

    public int revokeGrant(UUID id, Instant at, String reason) {
        return jdbc.sql("""
                update cc_marketplace_grant set status = 'REVOKED', revoked_at = ?, revoked_reason = ?
                where id = ? and status = 'ACTIVE'
                """)
                .params(Timestamp.from(at), reason, id)
                .update();
    }

    public boolean planExists(UUID id) {
        return jdbc.sql("select exists(select 1 from cc_billing_plan where id = ?)")
                .param(id)
                .query(Boolean.class)
                .single();
    }

    // ---- Mappers ----

    private static PublisherRow mapPublisher(ResultSet rs, int rowNum) throws SQLException {
        return new PublisherRow(
                rs.getObject("id", UUID.class),
                rs.getString("code"),
                rs.getString("name"),
                rs.getString("kind"),
                rs.getString("contact_email"),
                rs.getString("status"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getObject("created_by", UUID.class),
                instantOrNull(rs, "suspended_at"),
                rs.getString("suspended_reason"));
    }

    private static ListingRow mapListing(ResultSet rs, int rowNum) throws SQLException {
        return new ListingRow(
                rs.getObject("id", UUID.class),
                rs.getObject("publisher_id", UUID.class),
                rs.getString("publisher_code"),
                rs.getString("publisher_name"),
                rs.getString("publisher_status"),
                rs.getString("publisher_kind"),
                rs.getString("code"),
                rs.getString("name"),
                rs.getString("category"),
                rs.getString("summary"),
                rs.getString("edition_code"),
                rs.getString("status"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getObject("created_by", UUID.class),
                instantOrNull(rs, "published_at"),
                instantOrNull(rs, "withdrawn_at"),
                rs.getString("withdrawn_reason"));
    }

    private static VersionRow mapVersion(ResultSet rs, int rowNum) throws SQLException {
        long size = rs.getLong("artifact_size_bytes");
        Long artifactSizeBytes = rs.wasNull() ? null : size;
        return new VersionRow(
                rs.getObject("id", UUID.class),
                rs.getObject("listing_id", UUID.class),
                rs.getString("version"),
                rs.getString("min_app_version"),
                rs.getString("max_app_version"),
                rs.getString("artifact_name"),
                rs.getString("artifact_sha256").trim(),
                artifactSizeBytes,
                rs.getString("release_notes"),
                rs.getString("security_review_status"),
                rs.getString("security_review_note"),
                instantOrNull(rs, "security_reviewed_at"),
                rs.getObject("security_reviewed_by", UUID.class),
                rs.getString("certification_status"),
                rs.getString("certification_note"),
                instantOrNull(rs, "certified_at"),
                rs.getObject("certified_by", UUID.class),
                rs.getString("status"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getObject("created_by", UUID.class),
                instantOrNull(rs, "published_at"),
                instantOrNull(rs, "withdrawn_at"),
                rs.getString("withdrawn_reason"),
                rs.getString("document"),
                rs.getString("document_hash"),
                rs.getString("key_id"));
    }

    private static CatalogRow mapCatalog(ResultSet rs, int rowNum) throws SQLException {
        long size = rs.getLong("v_artifact_size_bytes");
        Long artifactSizeBytes = rs.wasNull() ? null : size;
        return new CatalogRow(
                mapListing(rs, rowNum),
                new CatalogVersion(
                        rs.getObject("v_id", UUID.class),
                        rs.getString("v_version"),
                        rs.getString("v_min_app_version"),
                        rs.getString("v_max_app_version"),
                        rs.getString("v_artifact_name"),
                        rs.getString("v_artifact_sha256").trim(),
                        artifactSizeBytes,
                        rs.getString("v_release_notes"),
                        rs.getString("v_published_at") == null
                                ? null
                                : rs.getTimestamp("v_published_at").toInstant(),
                        rs.getString("v_key_id"),
                        rs.getString("v_document_hash"),
                        rs.getString("v_document")));
    }

    private static AgentCatalogRow mapAgentCatalog(ResultSet rs, int rowNum) throws SQLException {
        ListingRow listing = mapListing(rs, rowNum);
        long size = rs.getLong("v_artifact_size_bytes");
        Long artifactSizeBytes = rs.wasNull() ? null : size;
        return new AgentCatalogRow(
                listing,
                new CatalogVersion(
                        rs.getObject("v_id", UUID.class),
                        rs.getString("v_version"),
                        rs.getString("v_min_app_version"),
                        rs.getString("v_max_app_version"),
                        rs.getString("v_artifact_name"),
                        rs.getString("v_artifact_sha256").trim(),
                        artifactSizeBytes,
                        rs.getString("v_release_notes"),
                        rs.getTimestamp("v_published_at") == null
                                ? null
                                : rs.getTimestamp("v_published_at").toInstant(),
                        rs.getString("v_key_id"),
                        rs.getString("v_document_hash"),
                        rs.getString("v_document")));
    }

    private static GrantRow mapGrant(ResultSet rs, int rowNum) throws SQLException {
        return new GrantRow(
                rs.getObject("id", UUID.class),
                rs.getObject("listing_id", UUID.class),
                rs.getString("listing_code"),
                rs.getString("listing_name"),
                rs.getObject("customer_id", UUID.class),
                rs.getObject("instance_id", UUID.class),
                rs.getObject("plan_id", UUID.class),
                rs.getString("status"),
                rs.getTimestamp("granted_at").toInstant(),
                rs.getObject("granted_by", UUID.class),
                instantOrNull(rs, "expires_at"),
                instantOrNull(rs, "revoked_at"),
                rs.getString("revoked_reason"));
    }

    private static Instant instantOrNull(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }

    private static Timestamp ts(Instant value) {
        return value == null ? null : Timestamp.from(value);
    }

    // ---- Lignes ----

    public record PublisherRow(
            UUID id,
            String code,
            String name,
            String kind,
            String contactEmail,
            String status,
            Instant createdAt,
            UUID createdBy,
            Instant suspendedAt,
            String suspendedReason) {}

    public record ListingRow(
            UUID id,
            UUID publisherId,
            String publisherCode,
            String publisherName,
            String publisherStatus,
            String publisherKind,
            String code,
            String name,
            String category,
            String summary,
            String editionCode,
            String status,
            Instant createdAt,
            UUID createdBy,
            Instant publishedAt,
            Instant withdrawnAt,
            String withdrawnReason) {}

    public record VersionRow(
            UUID id,
            UUID listingId,
            String version,
            String minAppVersion,
            String maxAppVersion,
            String artifactName,
            String artifactSha256,
            Long artifactSizeBytes,
            String releaseNotes,
            String securityReviewStatus,
            String securityReviewNote,
            Instant securityReviewedAt,
            UUID securityReviewedBy,
            String certificationStatus,
            String certificationNote,
            Instant certifiedAt,
            UUID certifiedBy,
            String status,
            Instant createdAt,
            UUID createdBy,
            Instant publishedAt,
            Instant withdrawnAt,
            String withdrawnReason,
            String document,
            String documentHash,
            String keyId) {}

    public record GrantRow(
            UUID id,
            UUID listingId,
            String listingCode,
            String listingName,
            UUID customerId,
            UUID instanceId,
            UUID planId,
            String status,
            Instant grantedAt,
            UUID grantedBy,
            Instant expiresAt,
            Instant revokedAt,
            String revokedReason) {}

    public record CatalogVersion(
            UUID id,
            String version,
            String minAppVersion,
            String maxAppVersion,
            String artifactName,
            String artifactSha256,
            Long artifactSizeBytes,
            String releaseNotes,
            Instant publishedAt,
            String keyId,
            String documentHash,
            String document) {}

    public record CatalogRow(ListingRow listing, CatalogVersion version) {}

    public record AgentCatalogRow(ListingRow listing, CatalogVersion version) {}

    public record ListingWrite(
            UUID id,
            UUID publisherId,
            String code,
            String name,
            String category,
            String summary,
            String editionCode,
            Instant createdAt,
            UUID createdBy) {}

    public record VersionWrite(
            UUID id,
            UUID listingId,
            String version,
            String minAppVersion,
            String maxAppVersion,
            String artifactName,
            String artifactSha256,
            Long artifactSizeBytes,
            String releaseNotes,
            Instant createdAt,
            UUID createdBy) {}

    public record GrantWrite(
            UUID id,
            UUID listingId,
            UUID customerId,
            UUID instanceId,
            UUID planId,
            Instant grantedAt,
            UUID grantedBy,
            Instant expiresAt) {}
}
