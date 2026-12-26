package com.authority.cc.retention.infrastructure.persistence;

import com.authority.cc.retention.domain.RetentionPolicy.Target;
import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Purge par lots des données périssables (L20, CC-ADR-030). Les noms de table proviennent de
 * l'énumération {@link Target} (aucune entrée utilisateur) ; les valeurs sont paramétrées. Chaque
 * suppression est bornée par {@code batchSize} via un sous-select {@code ctid} pour éviter les
 * verrous longs ; le reliquat est purgé aux passages suivants.
 */
@Repository
public class RetentionStore {

    private final JdbcClient jdbc;

    public RetentionStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public long countEligible(Target target, Instant cutoff) {
        String sql = "select count(*) from " + target.table() + " where " + condition(target);
        return jdbc.sql(sql).param(Timestamp.from(cutoff)).query(Long.class).single();
    }

    public int deleteBatch(Target target, Instant cutoff, int batchSize) {
        String sql = "delete from " + target.table() + " where ctid in (select ctid from "
                + target.table() + " where " + condition(target) + " limit ?)";
        return jdbc.sql(sql).param(Timestamp.from(cutoff)).param(batchSize).update();
    }

    private static String condition(Target target) {
        return switch (target) {
            case LOGIN_ATTEMPT -> "attempted_at < ?";
            case OPERATOR_SESSION, PORTAL_SESSION -> "coalesce(revoked_at, expires_at) < ?";
            case OIDC_AUTH_CODE -> "coalesce(consumed_at, expires_at) < ?";
            case OIDC_REFRESH_TOKEN -> "coalesce(revoked_at, rotated_at, expires_at) < ?";
            case ALERT_DELIVERY -> "created_at < ?";
        };
    }
}