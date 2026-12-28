package com.authority.cc.agent.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.authority.cc.agent.application.RuntimeClientPolicyService.RuntimeClientPolicy;
import org.junit.jupiter.api.Test;

class RuntimeClientPolicyServiceTest {

    private final RuntimeClientPolicyService service = new RuntimeClientPolicyService();

    @Test
    void requiresOsOrTpmWithoutSoftwareFallback() {
        RuntimeClientPolicy policy = service.current();
        assertEquals(1, policy.version());
        assertEquals("ed25519", policy.keyAlgorithm());
        assertEquals("OS_KEYSTORE_OR_TPM", policy.keyProtection().requirement());
        assertFalse(policy.keyProtection().softwareFallbackAllowed());
        assertTrue(policy.keyProtection().acceptedProviders().contains("WINDOWS_DPAPI"));
        assertTrue(policy.keyProtection().acceptedProviders().contains("LINUX_SECRET_SERVICE"));
        assertTrue(policy.keyProtection().acceptedProviders().contains("TPM2"));
    }

    @Test
    void cacheAndEnrollmentAreStrict() {
        RuntimeClientPolicy policy = service.current();
        assertTrue(policy.cache().atomic());
        assertEquals("0600", policy.cache().fileMode());
        assertEquals("0700", policy.cache().directoryMode());
        assertFalse(policy.cache().plaintextSecretsAllowed());
        assertTrue(policy.enrollment().tokenSingleUse());
        assertTrue(policy.enrollment().requiresMachineFingerprint());
        assertTrue(policy.enrollment().publicKeyOnly());
    }
}
