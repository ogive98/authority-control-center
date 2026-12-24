package com.authority.cc.oidc.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class OidcRulesTest {

    @Test
    void pkceS256MatchesRfc7636Vector() {
        assertEquals(
                "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
                OidcRules.s256("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"));
        assertTrue(OidcRules.verifyPkceS256(
                "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk",
                "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"));
        assertFalse(OidcRules.verifyPkceS256("too-short", "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"));
        assertFalse(OidcRules.verifyPkceS256(
                "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXj",
                "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"));
    }

    @Test
    void redirectUrisRequireHttpsOrLoopback() {
        assertTrue(OidcRules.isAllowedRedirectUri("https://pro.authority.test/auth/callback"));
        assertTrue(OidcRules.isAllowedRedirectUri("http://127.0.0.1:4280/callback"));
        assertTrue(OidcRules.isAllowedRedirectUri("http://localhost:8080/cb"));
        assertFalse(OidcRules.isAllowedRedirectUri("http://pro.authority.test/cb"));
        assertFalse(OidcRules.isAllowedRedirectUri("https://pro.authority.test/*"));
        assertFalse(OidcRules.isAllowedRedirectUri("https://pro.authority.test/cb#fragment"));
        assertFalse(OidcRules.isAllowedRedirectUri("https://user@pro.authority.test/cb"));
        assertFalse(OidcRules.isAllowedRedirectUri("javascript:alert(1)"));
        assertThrows(IllegalArgumentException.class, () -> OidcRules.validateRedirectUris(List.of()));
        assertEquals(
                List.of("https://pro.authority.test/cb"),
                OidcRules.validateRedirectUris(List.of(" https://pro.authority.test/cb ")));
    }

    @Test
    void scopesMustIncludeOpenidAndBeAllowed() {
        assertEquals(
                List.of("openid", "profile", "email"),
                OidcRules.normalizeAllowedScopes(null));
        assertEquals(
                List.of("openid", "offline_access"),
                OidcRules.normalizeRequestedScopes(
                        "offline_access openid", List.of("openid", "offline_access")));
        assertThrows(
                IllegalArgumentException.class,
                () -> OidcRules.normalizeRequestedScopes("profile", List.of("openid", "profile")));
        assertThrows(
                IllegalArgumentException.class,
                () -> OidcRules.normalizeRequestedScopes("openid admin", List.of("openid")));
        assertThrows(
                IllegalArgumentException.class,
                () -> OidcRules.normalizeRequestedScopes("openid unknown", OidcRules.SUPPORTED_SCOPES));
    }

    @Test
    void clientTypeAndIdsAreNormalized() {
        assertEquals("CONFIDENTIAL", OidcRules.normalizeClientType(" confidential "));
        assertThrows(IllegalArgumentException.class, () -> OidcRules.normalizeClientType("MACHINE"));
        assertTrue(OidcRules.isValidClientId("cc-authority-pro-1a2b3c4d"));
        assertFalse(OidcRules.isValidClientId("CC_UPPER"));
    }
}
