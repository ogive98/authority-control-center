package com.authority.cc.bootstrap.config;

import com.authority.cc.shared.crypto.ChallengeTokenService;
import com.authority.cc.shared.crypto.MfaCrypto;
import com.authority.cc.shared.crypto.SigningKeyCrypto;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class CryptoConfig {

    @Bean
    MfaCrypto mfaCrypto(
            @Value("${cc.security.mfa-encryption-key:}") String keyBase64,
            @Value("${cc.security.mfa-encryption-key-previous:}") String previousKeyBase64) {
        if (keyBase64 == null || keyBase64.isBlank()) {
            throw new IllegalStateException("CC_MFA_ENCRYPTION_KEY is required (base64, 32 bytes)");
        }
        List<byte[]> previous = previousKeyBase64 == null || previousKeyBase64.isBlank()
                ? List.of()
                : List.of(MfaCrypto.decodeKey(previousKeyBase64));
        return new MfaCrypto(MfaCrypto.decodeKey(keyBase64), previous);
    }

    @Bean
    ChallengeTokenService challengeTokenService(
            @Value("${cc.security.mfa-challenge-secret:}") String secretBase64,
            @Value("${cc.security.mfa-challenge-ttl:PT5M}") Duration ttl) {
        if (secretBase64 == null || secretBase64.isBlank()) {
            throw new IllegalStateException("CC_MFA_CHALLENGE_SECRET is required (base64, >= 32 bytes)");
        }
        return new ChallengeTokenService(Base64.getDecoder().decode(secretBase64.trim()), ttl);
    }

    @Bean
    SigningKeyCrypto signingKeyCrypto(
            @Value("${cc.security.signing-master-key:}") String masterKeyBase64,
            @Value("${cc.security.signing-master-key-previous:}") String previousKeyBase64) {
        List<byte[]> previous = previousKeyBase64 == null || previousKeyBase64.isBlank()
                ? List.of()
                : List.of(SigningKeyCrypto.decodeMasterKey(previousKeyBase64));
        return new SigningKeyCrypto(SigningKeyCrypto.decodeMasterKey(masterKeyBase64), previous);
    }
}
