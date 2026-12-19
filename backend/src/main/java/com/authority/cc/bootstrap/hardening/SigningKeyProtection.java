package com.authority.cc.bootstrap.hardening;

import com.authority.cc.licensing.application.SigningKeyService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Profile("!verify-audit")
@Order(Integer.MIN_VALUE + 2)
public class SigningKeyProtection implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SigningKeyProtection.class);

    private final SigningKeyService signingKeys;

    public SigningKeyProtection(SigningKeyService signingKeys) {
        this.signingKeys = signingKeys;
    }

    @Override
    public void run(ApplicationArguments args) {
        int count = signingKeys.protectKeysAtRest();
        if (count > 0) {
            log.info("Signing keys protected at rest: {}", count);
        }
    }
}
