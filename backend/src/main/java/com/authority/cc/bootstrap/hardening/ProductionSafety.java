package com.authority.cc.bootstrap.hardening;

import com.authority.cc.shared.crypto.SecretReference;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Refuse de démarrer en production (CC_ENV=production) avec une configuration dangereuse. */
@Component
@Profile("!verify-audit")
@Order(Integer.MIN_VALUE + 1)
public class ProductionSafety implements ApplicationRunner {

    private final Environment env;
    private final JdbcClient jdbc;
    private final boolean cookieSecure;
    private final String dbPassword;
    private final String mfaKey;
    private final String mfaPreviousKey;
    private final String challengeSecret;
    private final String signingMasterKey;
    private final boolean requireOpaque;

    public ProductionSafety(
            Environment env,
            JdbcClient jdbc,
            @Value("${cc.security.cookie-secure:false}") boolean cookieSecure,
            @Value("${spring.datasource.password:}") String dbPassword,
            @Value("${cc.security.mfa-encryption-key:}") String mfaKey,
            @Value("${cc.security.mfa-encryption-key-previous:}") String mfaPreviousKey,
            @Value("${cc.security.mfa-challenge-secret:}") String challengeSecret,
            @Value("${cc.security.signing-master-key:}") String signingMasterKey,
            @Value("${cc.secret-vault.require-opaque:false}") boolean requireOpaque) {
        this.env = env;
        this.jdbc = jdbc;
        this.cookieSecure = cookieSecure;
        this.dbPassword = dbPassword;
        this.mfaKey = mfaKey;
        this.mfaPreviousKey = mfaPreviousKey;
        this.challengeSecret = challengeSecret;
        this.signingMasterKey = signingMasterKey;
        this.requireOpaque = requireOpaque;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!"production".equals(env.getProperty("cc.env"))) {
            return;
        }
        List<String> violations = new ArrayList<>();
        if (!cookieSecure) {
            violations.add("cc.security.cookie-secure must be true");
        }
        String forwardHeaders = env.getProperty("server.forward-headers-strategy", "none");
        if (forwardHeaders == null || forwardHeaders.isBlank() || "none".equals(forwardHeaders)) {
            violations.add("server.forward-headers-strategy must be native or framework behind the TLS proxy");
        }
        if (dbPassword == null || dbPassword.isBlank() || "cc".equals(dbPassword) || dbPassword.endsWith("-dev")) {
            violations.add("spring.datasource.password must not be empty or a development default");
        }
        if (requireOpaque) {
            Map<String, String> rawReferences = new LinkedHashMap<>();
            rawReferences.put("CC_MFA_ENCRYPTION_KEY", mfaKey);
            rawReferences.put("CC_MFA_CHALLENGE_SECRET", challengeSecret);
            rawReferences.put("CC_SIGNING_MASTER_KEY", signingMasterKey);
            if (mfaPreviousKey != null && !mfaPreviousKey.isBlank()) {
                rawReferences.put("CC_MFA_ENCRYPTION_KEY_PREVIOUS", mfaPreviousKey);
            }
            List<String> literalNames = new ArrayList<>();
            for (Map.Entry<String, String> entry : rawReferences.entrySet()) {
                String raw = entry.getValue() == null ? "" : entry.getValue().trim();
                if (!raw.startsWith("file:") && !raw.startsWith("env:")) {
                    literalNames.add(entry.getKey());
                }
            }
            if (!literalNames.isEmpty()) {
                violations.add("CC_SECRET_REQUIRE_OPAQUE requires file: or env: references for "
                        + String.join(", ", literalNames));
            }
        }
        String resolvedMfaKey = resolvedValue("CC_MFA_ENCRYPTION_KEY", mfaKey, violations);
        String resolvedChallengeSecret = resolvedValue("CC_MFA_CHALLENGE_SECRET", challengeSecret, violations);
        String resolvedSigningMasterKey = resolvedValue("CC_SIGNING_MASTER_KEY", signingMasterKey, violations);
        if (resolvedMfaKey.equals(resolvedChallengeSecret)
                || resolvedMfaKey.equals(resolvedSigningMasterKey)
                || resolvedChallengeSecret.equals(resolvedSigningMasterKey)) {
            violations.add("CC_MFA_ENCRYPTION_KEY, CC_MFA_CHALLENGE_SECRET and CC_SIGNING_MASTER_KEY must be distinct");
        }
        if (mfaPreviousKey != null && !mfaPreviousKey.isBlank()) {
            String resolvedPrevious = resolvedValue("CC_MFA_ENCRYPTION_KEY_PREVIOUS", mfaPreviousKey, violations);
            if (!resolvedPrevious.equals(resolvedMfaKey)
                    && (resolvedPrevious.equals(resolvedChallengeSecret)
                            || resolvedPrevious.equals(resolvedSigningMasterKey))) {
                violations.add("CC_MFA_ENCRYPTION_KEY_PREVIOUS must be distinct from CC_MFA_CHALLENGE_SECRET and CC_SIGNING_MASTER_KEY");
            }
        }

        Boolean superuser = jdbc.sql("select rolsuper from pg_roles where rolname = current_user")
                .query(Boolean.class)
                .single();
        if (Boolean.TRUE.equals(superuser)) {
            violations.add("the application database role must not be a superuser");
        }
        Long ownedTables = jdbc.sql(
                        "select count(*) from pg_tables where schemaname = current_schema() and tableowner = current_user")
                .query(Long.class)
                .single();
        if (ownedTables != null && ownedTables > 0) {
            violations.add("the application database role must not own tables (use tools/db/roles.sql)");
        }
        for (String privilege : new String[] {"UPDATE", "DELETE", "TRUNCATE"}) {
            Boolean granted = jdbc.sql("select has_table_privilege(current_user, 'cc_audit_event', ?)")
                    .param(privilege)
                    .query(Boolean.class)
                    .single();
            if (!Boolean.FALSE.equals(granted)) {
                violations.add("the application database role must not have " + privilege + " on cc_audit_event");
            }
        }

        if (!violations.isEmpty()) {
            throw new IllegalStateException("Unsafe production configuration: " + String.join("; ", violations));
        }
    }

    private static String resolvedValue(String label, String raw, List<String> violations) {
        try {
            return SecretReference.resolve(label, raw).value();
        } catch (IllegalStateException e) {
            violations.add(label + " reference is unreadable");
            return "";
        }
    }
}
