package com.authority.cc.bootstrap.audit;

import com.authority.cc.shared.audit.AuditChainVerifier;
import com.authority.cc.shared.audit.AuditChainVerifier.Result;
import com.authority.cc.shared.audit.AuditChainVerifier.Row;
import java.sql.Timestamp;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** Mode « --verify-audit » : contrôle hors ligne d'une base restaurée, sans la modifier. */
@Component
@Profile("verify-audit")
public class AuditVerifyRunner implements ApplicationRunner {

    private static final int PAGE = 5000;

    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private volatile int exitCode = 1;

    public AuditVerifyRunner(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public int exitCode() {
        return exitCode;
    }

    @Override
    public void run(ApplicationArguments args) {
        Result result = AuditChainVerifier.verify(rows());
        if (!result.valid()) {
            System.out.println("AUDIT_CHAIN_BROKEN sequence=" + result.brokenSequence() + " verified=" + result.events()
                    + " reason=" + result.reason());
            exitCode = 1;
            return;
        }
        System.out.println("AUDIT_CHAIN_OK events=" + result.events()
                + " headSequence=" + result.headSequence() + " headHash=" + result.headHash());
        exitCode = 0;
    }

    private Iterator<Row> rows() {
        return new Iterator<>() {
            private List<Row> page = List.of();
            private int index = 0;
            private long lastSequence = 0;

            @Override
            public boolean hasNext() {
                if (index < page.size()) {
                    return true;
                }
                page = loadPage(lastSequence + 1);
                index = 0;
                return !page.isEmpty();
            }

            @Override
            public Row next() {
                Row row = page.get(index++);
                lastSequence = row.sequence();
                return row;
            }
        };
    }

    private List<Row> loadPage(long afterSequence) {
        return jdbc.sql("""
                        select sequence, id, occurred_at, actor_type, actor_id, action, target_type, target_id,
                               metadata::text as metadata, correlation_id, prev_hash, hash
                        from cc_audit_event where sequence >= ? order by sequence limit ?
                        """)
                .params(afterSequence, PAGE)
                .query((rs, rowNum) -> {
                    Map<String, String> metadata = new LinkedHashMap<>();
                    try {
                        Map<String, Object> raw = json.readValue(rs.getString("metadata"), new TypeReference<>() {});
                        boolean textual = true;
                        for (Map.Entry<String, Object> entry : raw.entrySet()) {
                            textual &= entry.getValue() instanceof String;
                            metadata.put(entry.getKey(), entry.getValue() instanceof String text ? text : "");
                        }
                        if (!textual) {
                            metadata = null;
                        }
                    } catch (Exception e) {
                        metadata = null;
                    }
                    Timestamp occurredAt = rs.getTimestamp("occurred_at");
                    return new Row(
                            rs.getLong("sequence"),
                            rs.getObject("id", UUID.class),
                            occurredAt == null ? null : occurredAt.toInstant(),
                            rs.getString("actor_type"),
                            rs.getString("actor_id"),
                            rs.getString("action"),
                            rs.getString("target_type"),
                            rs.getString("target_id"),
                            metadata,
                            rs.getString("correlation_id"),
                            rs.getString("prev_hash"),
                            rs.getString("hash"));
                })
                .list();
    }
}
