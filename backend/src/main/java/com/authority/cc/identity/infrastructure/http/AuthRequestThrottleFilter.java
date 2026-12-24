package com.authority.cc.identity.infrastructure.http;

import com.authority.cc.bootstrap.config.ProblemAuthenticationEntryPoint;
import com.authority.cc.identity.domain.IpRequestThrottle;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Limite par adresse IP des tentatives de connexion, de code MFA et de récupération. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class AuthRequestThrottleFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(AuthRequestThrottleFilter.class);
    private static final String AUTH_PATH_PREFIX = "/control/v1/operator/auth/";
    private static final java.util.List<String> PUBLIC_AUTH_PATHS = java.util.List.of(
            "/control/v1/public/auth/login",
            "/control/v1/public/auth/register",
            "/control/v1/public/auth/mfa/verify",
            "/control/v1/oidc/token");

    private final IpRequestThrottle throttle;
    private final Duration window;

    public AuthRequestThrottleFilter(
            @Value("${cc.security.auth-rate-limit:10}") int limit,
            @Value("${cc.security.auth-rate-window:PT60S}") Duration window) {
        this.throttle = new IpRequestThrottle(limit, window, Clock.systemUTC());
        this.window = window;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String uri = request.getRequestURI();
        boolean authPath = uri.startsWith(AUTH_PATH_PREFIX) || PUBLIC_AUTH_PATHS.contains(uri);
        if (!HttpMethod.POST.name().equals(request.getMethod()) || !authPath) {
            chain.doFilter(request, response);
            return;
        }
        String address = request.getRemoteAddr();
        if (throttle.tryAcquire(address)) {
            chain.doFilter(request, response);
            return;
        }
        log.warn("Authentication rate limit reached for address {}", address);
        response.setHeader("Retry-After", Long.toString(window.toSeconds()));
        ProblemAuthenticationEntryPoint.write(
                response,
                request,
                HttpStatus.TOO_MANY_REQUESTS,
                "CC.RATE_LIMITED",
                "Too many authentication requests from this address; try again after "
                        + window.toSeconds() + " seconds");
    }
}
