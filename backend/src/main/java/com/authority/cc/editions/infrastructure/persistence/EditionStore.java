package com.authority.cc.editions.infrastructure.persistence;

import com.authority.cc.editions.domain.Edition;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class EditionStore {

    private static final RowMapper<Edition> MAPPER = (rs, rowNum) -> new Edition(
            rs.getString("code"),
            rs.getString("label"),
            rs.getString("description"),
            rs.getString("status"),
            rs.getInt("sort_order"),
            rs.getTimestamp("created_at").toInstant());

    private final JdbcClient jdbc;

    public EditionStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Edition> list() {
        return jdbc.sql("select code, label, description, status, sort_order, created_at from cc_edition order by sort_order, code")
                .query(MAPPER)
                .list();
    }

    public Optional<Edition> findByCode(String code) {
        return jdbc.sql("select code, label, description, status, sort_order, created_at from cc_edition where code = ?")
                .param(code)
                .query(MAPPER)
                .optional();
    }

    public int nextSortOrder() {
        return jdbc.sql("select coalesce(max(sort_order), 0) + 10 from cc_edition")
                .query(Integer.class)
                .single();
    }

    public void insert(Edition edition) {
        jdbc.sql("""
                insert into cc_edition (code, label, description, status, sort_order, created_at)
                values (?, ?, ?, ?, ?, ?)
                """)
                .params(
                        edition.code(),
                        edition.label(),
                        edition.description(),
                        edition.status(),
                        edition.sortOrder(),
                        Timestamp.from(edition.createdAt()))
                .update();
    }

    public int retire(String code) {
        return jdbc.sql("update cc_edition set status = 'RETIRED' where code = ? and status = 'ACTIVE'")
                .param(code)
                .update();
    }

    public int countInstancesInUse(String code) {
        return jdbc.sql("""
                select count(*) from cc_managed_instance
                where edition_code = ? and status not in ('REVOKED')
                """)
                .param(code)
                .query(Integer.class)
                .single();
    }
}
