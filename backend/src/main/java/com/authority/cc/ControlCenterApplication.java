package com.authority.cc;

import com.authority.cc.bootstrap.audit.AuditVerifyRunner;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;

@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
public class ControlCenterApplication {

    public static void main(String[] args) {
        boolean provision = false;
        boolean verifyAudit = false;
        for (String arg : args) {
            if ("--provision".equals(arg)) {
                provision = true;
            }
            if ("--verify-audit".equals(arg)) {
                verifyAudit = true;
            }
        }
        if (provision) {
            SpringApplication app = new SpringApplication(ControlCenterApplication.class);
            app.setWebApplicationType(WebApplicationType.NONE);
            app.setAdditionalProfiles("provision");
            try (ConfigurableApplicationContext context = app.run(args)) {
                // le provisioning s'exécute dans ProvisionRunner puis le contexte se ferme
            }
            return;
        }
        if (verifyAudit) {
            SpringApplication app = new SpringApplication(ControlCenterApplication.class);
            app.setWebApplicationType(WebApplicationType.NONE);
            app.setDefaultProperties(Map.of("spring.flyway.enabled", "false"));
            app.setAdditionalProfiles("verify-audit");
            try (ConfigurableApplicationContext context = app.run(args)) {
                int code = context.getBean(AuditVerifyRunner.class).exitCode();
                System.exit(SpringApplication.exit(context, () -> code));
            }
            return;
        }
        SpringApplication.run(ControlCenterApplication.class, args);
    }
}
