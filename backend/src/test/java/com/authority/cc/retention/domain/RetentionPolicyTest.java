package com.authority.cc.retention.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.authority.cc.retention.domain.RetentionPolicy.Target;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RetentionPolicyTest {

    @Test
    void cutoffSubtractsRetentionFromNow() {
        Instant now = Instant.parse("2026-12-26T06:00:00Z");
        assertEquals(
                Instant.parse("2026-11-26T06:00:00Z"),
                RetentionPolicy.cutoff(now, Duration.ofDays(30)));
    }

    @Test
    void totalSumsAllCounts() {
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("loginAttempts", 3L);
        counts.put("operatorSessions", 2L);
        counts.put("alertDeliveries", 0L);
        assertEquals(5L, RetentionPolicy.total(counts));
        assertEquals(0L, RetentionPolicy.total(Map.of()));
    }

    @Test
    void targetsExposeStableKeysAndTables() {
        assertEquals("loginAttempts", Target.LOGIN_ATTEMPT.key());
        assertEquals("cc_operator_login_attempt", Target.LOGIN_ATTEMPT.table());
        assertEquals("operatorSessions", Target.OPERATOR_SESSION.key());
        assertEquals("cc_operator_session", Target.OPERATOR_SESSION.table());
        assertEquals("portalSessions", Target.PORTAL_SESSION.key());
        assertEquals("cc_portal_session", Target.PORTAL_SESSION.table());
        assertEquals("oidcAuthCodes", Target.OIDC_AUTH_CODE.key());
        assertEquals("cc_oidc_auth_code", Target.OIDC_AUTH_CODE.table());
        assertEquals("oidcRefreshTokens", Target.OIDC_REFRESH_TOKEN.key());
        assertEquals("cc_oidc_refresh_token", Target.OIDC_REFRESH_TOKEN.table());
        assertEquals("alertDeliveries", Target.ALERT_DELIVERY.key());
        assertEquals("cc_alert_delivery", Target.ALERT_DELIVERY.table());
        assertEquals(6, Target.values().length);
    }
}