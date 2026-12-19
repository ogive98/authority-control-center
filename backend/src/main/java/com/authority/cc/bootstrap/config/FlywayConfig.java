package com.authority.cc.bootstrap.config;

import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class FlywayConfig {

    @Bean
    Flyway flyway(
            @Value("${spring.datasource.url}") String url,
            @Value("${spring.flyway.user:}") String user,
            @Value("${spring.flyway.password:}") String password,
            @Value("${spring.datasource.username}") String appUser,
            @Value("${spring.datasource.password}") String appPassword) {
        var configuration = Flyway.configure().locations("classpath:db/migration");
        configuration.dataSource(url, user.isBlank() ? appUser : user, user.isBlank() ? appPassword : password);
        Flyway flyway = configuration.load();
        flyway.migrate();
        return flyway;
    }
}
