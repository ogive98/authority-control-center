package com.authority.cc.customers.infrastructure.persistence;

import com.authority.cc.customers.domain.PlatformCustomer;
import com.authority.cc.customers.domain.TenantReference;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class CustomerStore {

    private static final RowMapper<PlatformCustomer> CUSTOMER_MAPPER = (rs, rowNum) -> new PlatformCustomer(
            rs.getObject("id", UUID.class),
            rs.getString("name"),
            rs.getString("contact_email"),
            rs.getString("status"),
            rs.getTimestamp("created_at").toInstant());

    private static final RowMapper<TenantReference> TENANT_MAPPER = (rs, rowNum) -> new TenantReference(
            rs.getObject("id", UUID.class),
            rs.getObject("customer_id", UUID.class),
            rs.getString("name"),
            rs.getTimestamp("created_at").toInstant());

    private final JdbcClient jdbc;

    public CustomerStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insertCustomer(PlatformCustomer customer) {
        jdbc.sql("""
                insert into cc_platform_customer (id, name, contact_email, status, created_at)
                values (?, ?, ?, ?, ?)
                """)
                .params(
                        customer.id(),
                        customer.name(),
                        customer.contactEmail(),
                        customer.status(),
                        Timestamp.from(customer.createdAt()))
                .update();
    }

    public void insertTenant(TenantReference tenant) {
        jdbc.sql("""
                insert into cc_tenant_reference (id, customer_id, name, created_at)
                values (?, ?, ?, ?)
                """)
                .params(tenant.id(), tenant.customerId(), tenant.name(), Timestamp.from(tenant.createdAt()))
                .update();
    }

    public Optional<PlatformCustomer> findById(UUID id) {
        return jdbc.sql("select id, name, contact_email, status, created_at from cc_platform_customer where id = ?")
                .param(id)
                .query(CUSTOMER_MAPPER)
                .optional();
    }

    public Optional<TenantReference> findTenantById(UUID id) {
        return jdbc.sql("select id, customer_id, name, created_at from cc_tenant_reference where id = ?")
                .param(id)
                .query(TENANT_MAPPER)
                .optional();
    }

    public List<TenantReference> findTenantsByCustomer(UUID customerId) {
        return jdbc.sql("""
                select id, customer_id, name, created_at from cc_tenant_reference
                where customer_id = ? order by created_at
                """)
                .param(customerId)
                .query(TENANT_MAPPER)
                .list();
    }

    public int updateStatus(UUID id, String status, String expectedStatus) {
        return jdbc.sql("""
                update cc_platform_customer set status = ? where id = ? and status = ?
                """)
                .params(status, id, expectedStatus)
                .update();
    }

    public List<PlatformCustomer> list(Instant before, int limit) {
        if (before == null) {
            return jdbc.sql("""
                    select id, name, contact_email, status, created_at from cc_platform_customer
                    order by created_at desc, id desc limit ?
                    """)
                    .param(limit)
                    .query(CUSTOMER_MAPPER)
                    .list();
        }
        return jdbc.sql("""
                select id, name, contact_email, status, created_at from cc_platform_customer
                where created_at < ? order by created_at desc, id desc limit ?
                """)
                .params(Timestamp.from(before), limit)
                .query(CUSTOMER_MAPPER)
                .list();
    }
}
