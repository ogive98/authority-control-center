package com.authority.cc.bootstrap.provision;

import com.authority.cc.identity.domain.Operator;
import com.authority.cc.identity.domain.OperatorRole;
import com.authority.cc.identity.infrastructure.persistence.OperatorStore;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.crypto.MfaCrypto;
import com.authority.cc.shared.crypto.RecoveryCodes;
import com.authority.cc.shared.crypto.Totp;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Provisionne le premier opérateur (ADMIN) : mot de passe BCrypt, secret TOTP chiffré AES-GCM,
 * lot de 3 clés de secours BCrypt. Les secrets ne sont affichés qu'une fois, jamais journalisés.
 */
@Component
@Profile("provision")
public class ProvisionRunner implements ApplicationRunner {

    private final OperatorStore store;
    private final PasswordEncoder passwordEncoder;
    private final MfaCrypto mfaCrypto;
    private final AuditService audit;
    private final Environment environment;

    public ProvisionRunner(
            OperatorStore store,
            PasswordEncoder passwordEncoder,
            MfaCrypto mfaCrypto,
            AuditService audit,
            Environment environment) {
        this.store = store;
        this.passwordEncoder = passwordEncoder;
        this.mfaCrypto = mfaCrypto;
        this.audit = audit;
        this.environment = environment;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        String email = require("CC_OPERATOR_EMAIL").trim().toLowerCase(Locale.ROOT);
        String password = require("CC_OPERATOR_PASSWORD");
        String displayName = environment.getProperty("CC_OPERATOR_DISPLAY_NAME", "Opérateur pilote");
        if (password.length() < 12) {
            throw new IllegalStateException("CC_OPERATOR_PASSWORD must be at least 12 characters");
        }
        if (password.length() > 200) {
            throw new IllegalStateException("CC_OPERATOR_PASSWORD is too long");
        }
        if (store.emailExists(email)) {
            throw new IllegalStateException("OPERATOR_ALREADY_EXISTS");
        }

        UUID operatorId = UUID.randomUUID();
        Instant now = Instant.now();
        String totpSecret = Totp.generateSecret();
        Operator operator = new Operator(
                operatorId,
                email,
                displayName,
                passwordEncoder.encode(password),
                mfaCrypto.encrypt(totpSecret),
                List.of(OperatorRole.ADMIN.name()),
                Operator.STATUS_ACTIVE,
                now,
                null,
                null,
                false,
                null);
        store.insert(operator);

        List<String> recoveryCodes = RecoveryCodes.generateBatch();
        UUID batchId = UUID.randomUUID();
        for (int i = 0; i < recoveryCodes.size(); i++) {
            store.insertRecoveryCode(
                    UUID.randomUUID(),
                    operatorId,
                    batchId,
                    i,
                    passwordEncoder.encode(RecoveryCodes.normalize(recoveryCodes.get(i))),
                    now);
        }

        audit.append(
                "SYSTEM",
                "provision",
                "OPERATOR_PROVISIONED",
                "OPERATOR",
                operatorId.toString(),
                Map.of("email", email, "roles", OperatorRole.ADMIN.name()));

        System.out.println("OPERATOR_PROVISIONED id=" + operatorId);
        System.out.println("email=" + email);
        System.out.println("TOTP_SECRET=" + totpSecret);
        System.out.println("TOTP_URI=" + Totp.otpauthUri("AUTHORITY Control Center", email, totpSecret));
        System.out.println("RECOVERY_CODES=" + String.join(",", recoveryCodes));
    }

    private String require(String name) {
        String value = environment.getProperty(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }
}
