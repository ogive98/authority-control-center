package com.authority.cc.bootstrap.config;

import com.authority.cc.slo.domain.SloTargets;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class SloConfig {

    @Bean
    SloTargets sloTargets(
            @Value("${cc.slo.targets.availability-percent:99.5}") double availabilityPercent,
            @Value("${cc.slo.targets.login-p95-ms:2000}") int loginP95Ms,
            @Value("${cc.slo.targets.heartbeat-p95-ms:500}") int heartbeatP95Ms,
            @Value("${cc.slo.targets.license-p95-ms:300}") int licenseP95Ms,
            @Value("${cc.slo.targets.backup-max-age-hours:24}") int backupMaxAgeHours,
            @Value("${cc.slo.targets.restore-max-age-days:90}") int restoreMaxAgeDays) {
        return new SloTargets(
                availabilityPercent,
                loginP95Ms,
                heartbeatP95Ms,
                licenseP95Ms,
                backupMaxAgeHours,
                restoreMaxAgeDays);
    }
}
