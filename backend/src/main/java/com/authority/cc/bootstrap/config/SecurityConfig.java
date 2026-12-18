package com.authority.cc.bootstrap.config;

import com.authority.cc.identity.application.SessionService;
import com.authority.cc.identity.infrastructure.http.SessionAuthFilter;
import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SecurityConfig {

    @Bean
    SecurityFilterChain controlCenterSecurity(HttpSecurity http, SessionService sessions) throws Exception {
        ProblemAuthenticationEntryPoint entryPoint = new ProblemAuthenticationEntryPoint();
        SessionAuthFilter sessionFilter = new SessionAuthFilter(sessions);
        return http.csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .cors(AbstractHttpConfigurer::disable)
                .anonymous(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.dispatcherTypeMatchers(DispatcherType.ERROR)
                        .permitAll()
                        .requestMatchers(HttpMethod.GET, "/control/v1/health")
                        .permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info")
                        .permitAll()
                        .requestMatchers(
                                HttpMethod.POST,
                                "/control/v1/operator/auth/login",
                                "/control/v1/operator/auth/mfa/verify",
                                "/control/v1/operator/auth/recovery",
                                "/control/v1/installations/enroll",
                                "/control/v1/installations/heartbeat",
                                "/control/v1/installations/telemetry",
                                "/control/v1/installations/registry",
                                "/control/v1/installations/current/commands/*/result")
                        .permitAll()
                        .requestMatchers(
                                HttpMethod.GET,
                                "/control/v1/keys/license",
                                "/control/v1/keys/release",
                                "/control/v1/installations/current/license",
                                "/control/v1/installations/current/entitlements",
                                "/control/v1/installations/current/commands",
                                "/control/v1/installations/current/release")
                        .permitAll()
                        .anyRequest()
                        .authenticated())
                .exceptionHandling(ex -> ex.authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler((request, response, denied) -> ProblemAuthenticationEntryPoint.write(
                                response,
                                request,
                                org.springframework.http.HttpStatus.FORBIDDEN,
                                "CC.FORBIDDEN",
                                "Access denied")))
                .addFilterBefore(sessionFilter, UsernamePasswordAuthenticationFilter.class)
                .build();
    }
}
