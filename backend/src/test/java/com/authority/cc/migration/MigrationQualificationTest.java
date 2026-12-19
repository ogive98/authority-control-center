package com.authority.cc.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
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
                "cc_billing_payment"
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
        }
    }
}
