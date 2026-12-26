package com.authority.cc.bootstrap.config;

import com.authority.cc.shared.crypto.ChallengeTokenService;
import com.authority.cc.shared.crypto.MfaCrypto;
import com.authority.cc.shared.crypto.SecretReference;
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
            @Value("${cc.security.mfa-encryption-key:}") String keyReference,
            @Value("${cc.security.mfa-encryption-key-previous:}") String previousKeyReference) {
        SecretReference resolved = SecretReference.resolve("mfa-encryption-key", keyReference);
        if (resolved.value().isBlank()) {
            throw new IllegalStateException("CC_MFA_ENCRYPTION_KEY is required (base64, 32 bytes)");
        }
        List<byte[]> previous = previousKeyReference == null || previousKeyReference.isBlank()
                ? List.of()
                : List.of(MfaCrypto.decodeKey(
                        SecretReference.resolve("mfa-encryption-key-previous", previousKeyReference).value()));
        return new MfaCrypto(MfaCrypto.decodeKey(resolved.value()), previous);
    }

    @Bean
    ChallengeTokenService challengeTokenService(
            @Value("${cc.security.mfa-challenge-secret:}") String secretReference,
            @Value("${cc.security.mfa-challenge-ttl:PT5M}") Duration ttl) {
        String secretBase64 = SecretReference.resolve("mfa-challenge-secret", secretReference).value();
        if (secretBase64.isBlank()) {
            throw new IllegalStateException("CC_MFA_CHALLENGE_SECRET is required (base64, >= 32 bytes)");
        }
        return new ChallengeTokenService(Base64.getDecoder().decode(secretBase64.trim()), ttl);
    }

    @Bean
    SigningKeyCrypto signingKeyCrypto(
            @Value("${cc.security.signing-master-key:}") String masterKeyReference,
            @Value("${cc.security.signing-master-key-previous:}") String previousKeyReference) {
        String masterKeyBase64 = SecretReference.resolve("signing-master-key", masterKeyReference).value();
        List<byte[]> previous = previousKeyReference == null || previousKeyReference.isBlank()
                ? List.of()
                : List.of(SigningKeyCrypto.decodeMasterKey(
                        SecretReference.resolve("signing-master-key-previous", previousKeyReference).value()));
        return new SigningKeyCrypto(SigningKeyCrypto.decodeMasterKey(masterKeyBase64), previous);
    }
}
