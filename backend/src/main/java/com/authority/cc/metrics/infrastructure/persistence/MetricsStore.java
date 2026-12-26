package com.authority.cc.metrics.infrastructure.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class MetricsStore {

    private final JdbcClient jdbc;

    public MetricsStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Compteurs métier agrégés uniquement (aucune donnée nominative, aucun secret). */
    public Snapshot snapshot(Instant since24h) {
        Timestamp since = Timestamp.from(since24h);
        return jdbc.sql("""
                select
                  (select count(*) from cc_platform_customer where status = 'ACTIVE') as customers_active,
                  (select count(*) from cc_managed_instance where status = 'ACTIVE') as instances_active,
                  (select count(*) from cc_installation where status = 'ACTIVE') as installations_active,
                  (select count(*) from cc_license where status = 'ISSUED') as licenses_issued,
                  (select count(*) from cc_license where status = 'REVOKED') as licenses_revoked,
                  (select count(*) from cc_billing_subscription where status = 'ACTIVE') as subscriptions_active,
                  (select count(*) from cc_billing_invoice where status in ('DRAFT', 'ISSUED')) as invoices_open,
                  (select count(*) from cc_support_ticket
                    where status in ('OPEN', 'IN_PROGRESS', 'WAITING_CUSTOMER')) as tickets_open,
                  (select count(*) from cc_portal_account where status = 'ACTIVE') as portal_accounts_active,
                  (select count(*) from cc_oidc_client where status = 'ACTIVE') as oidc_clients_active,
                  (select count(*) from cc_operation where approval_state = 'PENDING_APPROVAL') as approvals_pending,
                  (select count(*) from cc_alert_delivery where status = 'FAILED') as alert_deliveries_failed,
                  (select count(*) from cc_audit_event
                    where action = 'RUNTIME_BOOTSTRAP_PULLED' and occurred_at >= ?) as runtime_bootstrap_pulls_24h,
                  (select count(*) from cc_audit_event
                    where action in ('RUNTIME_BOOTSTRAP_REFUSED', 'INSTALLATION_AUTH_REJECTED')
                      and occurred_at >= ?) as runtime_bootstrap_refusals_24h
                """)
                .params(since, since)
                .query((rs, rowNum) -> new Snapshot(
                        rs.getLong("customers_active"),
                        rs.getLong("instances_active"),
                        rs.getLong("installations_active"),
                        rs.getLong("licenses_issued"),
                        rs.getLong("licenses_revoked"),
                        rs.getLong("subscriptions_active"),
                        rs.getLong("invoices_open"),
                        rs.getLong("tickets_open"),
                        rs.getLong("portal_accounts_active"),
                        rs.getLong("oidc_clients_active"),
                        rs.getLong("approvals_pending"),
                        rs.getLong("alert_deliveries_failed"),
                        rs.getLong("runtime_bootstrap_pulls_24h"),
                        rs.getLong("runtime_bootstrap_refusals_24h")))
                .single();
    }

    public record Snapshot(
            long customersActive,
            long instancesActive,
            long installationsActive,
            long licensesIssued,
            long licensesRevoked,
            long subscriptionsActive,
            long invoicesOpen,
            long ticketsOpen,
            long portalAccountsActive,
            long oidcClientsActive,
            long approvalsPending,
            long alertDeliveriesFailed,
            long runtimeBootstrapPulls24h,
            long runtimeBootstrapRefusals24h) {}
}
