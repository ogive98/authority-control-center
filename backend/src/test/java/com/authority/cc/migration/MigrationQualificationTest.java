package com.authority.cc.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "CC_CI_DB_URL", matches = ".+")
class MigrationQualificationTest {

    @Test
    void migrationsApplyValidateAndCreateAdminTables() throws Exception {
        String url = System.getenv("CC_CI_DB_URL");
        String user = System.getenv("CC_CI_DB_USER");
        String password = System.getenv("CC_CI_DB_PASSWORD");

        Flyway flyway = Flyway.configure()
                .dataSource(url, user, password)
                .locations("classpath:db/migration")
                .load();
        var result = flyway.migrate();
        assertTrue(result.migrationsExecuted >= 1, "expected at least one migration on a fresh database");
        flyway.validate();

        try (Connection connection = DriverManager.getConnection(url, user, password);
                Statement statement = connection.createStatement()) {
            for (String table : new String[] {
                "cc_operator",
                "cc_operator_session",
                "cc_operator_recovery_code",
                "cc_audit_event",
                "cc_audit_anchor",
                "cc_edition",
                "cc_signing_key",
                "cc_platform_customer",
                "cc_tenant_reference",
                "cc_managed_instance",
                "cc_enrollment_token",
                "cc_installation",
                "cc_license",
                "cc_license_event",
                "cc_operation",
                "cc_entitlement_assignment",
                "cc_entitlement_module",
                "cc_entitlement_limit",
                "cc_entitlement_event",
                "cc_role",
                "cc_permission",
                "cc_role_permission",
                "cc_policy",
                "cc_installation_telemetry",
                "cc_command",
                "cc_command_event",
                "cc_installation_registry",
                "cc_installation_component",
                "cc_component_governance",
                "cc_release_manifest",
                "cc_release_event",
                "cc_billing_plan",
                "cc_billing_subscription",
                "cc_billing_invoice",
                "cc_billing_payment",
                "cc_billing_credit_note",
                "cc_billing_reminder",
                "cc_slo_minute",
                "cc_portal_account",
                "cc_portal_session",
                "cc_portal_checkout",
                "cc_portal_payment_event",
                "cc_oidc_client",
                "cc_oidc_auth_code",
                "cc_oidc_refresh_token",
                "cc_alert_delivery",
                "cc_support_remote_session",
                "cc_support_remote_action",
                "cc_agent_certificate"
            }) {
                try (ResultSet rs = statement.executeQuery(
                        "SELECT count(*) FROM information_schema.tables WHERE table_name = '" + table + "'")) {
                    rs.next();
                    assertEquals(1, rs.getInt(1), "missing table " + table);
                }
            }
            try (ResultSet rs = statement.executeQuery(
                    "SELECT code FROM cc_edition WHERE status = 'ACTIVE' ORDER BY sort_order")) {
                StringBuilder codes = new StringBuilder();
                while (rs.next()) {
                    if (codes.length() > 0) {
                        codes.append(",");
                    }
                    codes.append(rs.getString(1));
                }
                assertEquals("standard,standalone,hybrid,pro,classic", codes.toString());
            }
            try (ResultSet rs = statement.executeQuery(
                    "SELECT string_agg(code, ',' ORDER BY code) FROM cc_role")) {
                rs.next();
                assertEquals("ADMIN,AUDITOR,OPERATOR", rs.getString(1));
            }
            try (ResultSet rs = statement.executeQuery(
                    "SELECT string_agg(code, ',' ORDER BY code) FROM cc_permission")) {
                rs.next();
                assertEquals("approve,create,execute,export,read,revoke,update", rs.getString(1));
            }
            try (ResultSet rs = statement.executeQuery(
                    "SELECT role_code, count(*) FROM cc_role_permission GROUP BY role_code ORDER BY role_code")) {
                StringBuilder counts = new StringBuilder();
                while (rs.next()) {
                    if (counts.length() > 0) {
                        counts.append(",");
                    }
                    counts.append(rs.getString(1)).append("=").append(rs.getInt(2));
                }
                assertEquals("ADMIN=7,AUDITOR=2,OPERATOR=5", counts.toString());
            }
            try (ResultSet rs = statement.executeQuery("""
                    select count(*)
                    from information_schema.columns c
                    join pg_attribute a on a.attrelid = 'cc_signing_key'::regclass and a.attname = c.column_name
                    where c.table_name = 'cc_signing_key' and c.column_name = 'private_key_pkcs8_enc'
                      and not a.attnotnull
                    """)) {
                rs.next();
                assertEquals(1, rs.getInt(1), "private_key_pkcs8_enc column expected (V8)");
            }
            try (ResultSet rs = statement.executeQuery("""
                    select a.attnotnull from pg_attribute a
                    where a.attrelid = 'cc_signing_key'::regclass and a.attname = 'private_key_pkcs8'
                    """)) {
                rs.next();
                assertEquals(false, rs.getBoolean(1), "private_key_pkcs8 must be nullable after V8");
            }
            try (ResultSet rs = statement.executeQuery(
                    "select count(*) from pg_constraint where conrelid = 'cc_signing_key'::regclass"
                            + " and conname = 'cc_signing_key_private_key_present'")) {
                rs.next();
                assertEquals(1, rs.getInt(1), "cc_signing_key_private_key_present constraint expected");
            }
            try (ResultSet rs = statement.executeQuery("""
                    select
                      (select count(*) from information_schema.columns
                        where table_name = 'cc_operator'
                          and column_name in ('disabled_at', 'disabled_reason', 'password_changed_at', 'must_change_password')),
                      (select is_nullable from information_schema.columns
                        where table_name = 'cc_operator' and column_name = 'must_change_password'),
                      (select count(*) from information_schema.columns
                        where table_name = 'cc_signing_key' and column_name in ('retired_at', 'retired_reason'))
                    """)) {
                rs.next();
                assertEquals(4, rs.getInt(1), "V9 operator columns expected");
                assertEquals("NO", rs.getString(2), "must_change_password must be not null (V9)");
                assertEquals(2, rs.getInt(3), "V9 signing key columns expected");
            }
            try (ResultSet rs = statement.executeQuery("""
                    select
                      (select count(*) from information_schema.columns
                        where table_name = 'cc_operation'
                          and column_name in ('decided_by', 'decided_at', 'decision_reason', 'expires_at', 'payload_hash', 'payload_summary')),
                      (select count(*) from information_schema.columns
                        where table_name = 'cc_operation'
                          and column_name in ('decided_by', 'decided_at', 'decision_reason', 'expires_at', 'payload_hash', 'payload_summary')
                          and is_nullable = 'YES'),
                      (select count(*) from pg_indexes
                        where tablename = 'cc_operation' and indexname = 'cc_operation_pending_idx'),
                      (select count(*) from pg_indexes
                        where tablename = 'cc_operator_session' and indexname = 'cc_operator_session_active_idx')
                    """)) {
                rs.next();
                assertEquals(6, rs.getInt(1), "V12 cc_operation columns expected");
                assertEquals(6, rs.getInt(2), "V12 cc_operation columns must be nullable");
                assertEquals(1, rs.getInt(3), "cc_operation_pending_idx expected (V12)");
                assertEquals(1, rs.getInt(4), "cc_operator_session_active_idx expected (V12)");
            }
            try (ResultSet rs = statement.executeQuery(
                    "select pg_get_constraintdef(oid) from pg_constraint"
                            + " where conrelid = 'cc_operation'::regclass and conname = 'cc_operation_approval_state_check'")) {
                assertTrue(rs.next(), "cc_operation_approval_state_check expected");
                String definition = rs.getString(1);
                assertTrue(
                        definition.contains("'CANCELLED'") && definition.contains("'EXPIRED'"),
                        "approval_state check must include CANCELLED and EXPIRED (V12): " + definition);
            }
            try (ResultSet rs = statement.executeQuery("""
                    select
                      (select count(*) from information_schema.columns
                        where table_name = 'cc_slo_minute'
                          and column_name in ('bucket_start', 'endpoint', 'requests', 'errors', 'le_50', 'le_100',
                            'le_200', 'le_300', 'le_500', 'le_1000', 'le_2000', 'le_5000', 'le_10000', 'le_inf',
                            'max_ms', 'updated_at')),
                      (select count(*) from pg_indexes
                        where tablename = 'cc_slo_minute' and indexname = 'cc_slo_minute_bucket_idx'),
                      (select count(*) from pg_constraint
                        where conrelid = 'cc_slo_minute'::regclass and conname = 'cc_slo_minute_endpoint_check')
                    """)) {
                rs.next();
                assertEquals(16, rs.getInt(1), "V13 cc_slo_minute columns expected");
                assertEquals(1, rs.getInt(2), "cc_slo_minute_bucket_idx expected (V13)");
                assertEquals(1, rs.getInt(3), "cc_slo_minute_endpoint_check expected (V13)");
            }
            try (ResultSet rs = statement.executeQuery("""
                    select
                      (select count(*) from information_schema.columns
                        where table_name = 'cc_portal_account'
                          and column_name in ('mfa_totp_secret_enc', 'mfa_enabled', 'mfa_enabled_at')),
                      (select is_nullable from information_schema.columns
                        where table_name = 'cc_portal_account' and column_name = 'mfa_enabled'),
                      (select count(*) from pg_constraint
                        where conrelid = 'cc_oidc_client'::regclass
                          and conname = 'cc_oidc_client_client_type_check'),
                      (select count(*) from pg_indexes
                        where tablename = 'cc_oidc_refresh_token' and indexname = 'cc_oidc_refresh_family_idx')
                    """)) {
                rs.next();
                assertEquals(3, rs.getInt(1), "V15 cc_portal_account MFA columns expected");
                assertEquals("NO", rs.getString(2), "mfa_enabled must be not null (V15)");
                assertEquals(1, rs.getInt(3), "cc_oidc_client_client_type_check expected (V15)");
                assertEquals(1, rs.getInt(4), "cc_oidc_refresh_family_idx expected (V15)");
            }
            try (ResultSet rs = statement.executeQuery("""
                    select
                      (select count(*) from information_schema.columns
                        where table_name = 'cc_support_remote_session'
                          and column_name in ('subscription_id', 'consent_id', 'status', 'reason', 'opened_at',
                            'opened_by', 'expires_at', 'ended_at', 'ended_by', 'ended_reason')),
                      (select count(*) from pg_indexes
                        where tablename = 'cc_support_remote_action'
                          and indexname = 'cc_support_remote_action_idem_idx'),
                      (select pg_get_constraintdef(oid) from pg_constraint
                        where conrelid = 'cc_support_ticket_event'::regclass
                          and conname = 'cc_support_ticket_event_event_type_check')
                    """)) {
                rs.next();
                assertEquals(10, rs.getInt(1), "V16 cc_support_remote_session columns expected");
                assertEquals(1, rs.getInt(2), "cc_support_remote_action_idem_idx expected (V16)");
                String definition = rs.getString(3);
                assertTrue(
                        definition != null && definition.contains("'REMOTE_SESSION_OPENED'")
                                && definition.contains("'REMOTE_COMMAND_REQUESTED'"),
                        "ticket event check must include remote support event types (V16): " + definition);
            }
        }
        verifyLeastPrivilegeRoles();
    }

    private void verifyLeastPrivilegeRoles() throws Exception {
        String url = System.getenv("CC_CI_DB_URL");
        String user = System.getenv("CC_CI_DB_USER");
        String password = System.getenv("CC_CI_DB_PASSWORD");
        String appPassword = System.getenv().getOrDefault("CC_CI_APP_DB_PASSWORD", "ci-disposable-app");

        try (Connection connection = DriverManager.getConnection(url, user, password);
                Statement statement = connection.createStatement()) {
            boolean canManageRoles;
            boolean roleExists;
            try (ResultSet rs = statement.executeQuery(
                    "select rolsuper or rolcreaterole, exists(select 1 from pg_roles where rolname = 'cc_app')"
                            + " from pg_roles where rolname = current_user")) {
                rs.next();
                canManageRoles = rs.getBoolean(1);
                roleExists = rs.getBoolean(2);
            }
            if (!roleExists) {
                assertTrue(canManageRoles, "cc_app is missing and the migration role cannot create it (run tools/db/roles.sql)");
                for (String sql : Files.readString(Path.of("../tools/db/roles.sql")).split(";\\s*\\n\\s*\\n")) {
                    if (!sql.isBlank()) {
                        statement.execute(sql);
                    }
                }
                statement.execute("alter database \"" + connection.getCatalog() + "\" owner to cc_migrator");
            }
            if (canManageRoles) {
                statement.execute("alter role cc_app password '" + appPassword + "'");
            }
        }

        try (Connection app = DriverManager.getConnection(url, "cc_app", appPassword);
                Statement statement = app.createStatement()) {
            statement.executeQuery("select count(*) from cc_audit_event");
            assertDenied(statement, "update cc_audit_event set actor_id = actor_id");
            assertDenied(statement, "delete from cc_audit_event");
            assertDenied(statement, "truncate cc_audit_event");
            statement.execute("""
                    insert into cc_audit_event
                      (id, occurred_at, actor_type, actor_id, action, target_type, target_id, metadata,
                       correlation_id, prev_hash, hash)
                    values (gen_random_uuid(), now(), 'TEST', null, 'ROLE_PROBE', null, null, '{}'::jsonb,
                            null, repeat('0', 64), repeat('0', 64))
                    """);
            assertDenied(statement, "alter table cc_audit_event drop constraint cc_audit_event_pkey");
        }
    }

    private static void assertDenied(Statement statement, String sql) throws Exception {
        SQLException denied = assertThrows(SQLException.class, () -> statement.execute(sql), "expected refusal: " + sql);
        assertEquals("42501", denied.getSQLState(), "expected privilege violation for: " + sql);
    }
}
