package com.authority.cc.bootstrap.hardening;

import com.authority.cc.identity.application.MfaSecretRotationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Profile("!verify-audit")
@Order(Integer.MIN_VALUE + 3)
public class MfaSecretProtection implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(MfaSecretProtection.class);

    private final MfaSecretRotationService rotation;

    public MfaSecretProtection(MfaSecretRotationService rotation) {
        this.rotation = rotation;
    }

    @Override
    public void run(ApplicationArguments args) {
        int count = rotation.reEncryptStoredSecrets();
        if (count > 0) {
            log.info("MFA secrets re-encrypted with the current key: {}", count);
        }
    }
}
