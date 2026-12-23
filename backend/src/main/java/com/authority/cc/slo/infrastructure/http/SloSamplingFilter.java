package com.authority.cc.slo.infrastructure.http;

import com.authority.cc.slo.application.SloRecorder;
import com.authority.cc.slo.domain.SloEndpoint;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Échantillonne durée et statut des SLI fermés (santé, connexion, battement signé, licence). */
@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class SloSamplingFilter extends OncePerRequestFilter {

    private final SloRecorder recorder;

    public SloSamplingFilter(SloRecorder recorder) {
        this.recorder = recorder;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"REQUEST".equals(request.getDispatcherType().name());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        SloEndpoint endpoint = SloEndpoint.match(request.getMethod(), request.getRequestURI());
        if (endpoint == null) {
            chain.doFilter(request, response);
            return;
        }
        long start = System.nanoTime();
        int status = 500;
        try {
            chain.doFilter(request, response);
            status = response.getStatus();
        } finally {
            recorder.record(endpoint, status, System.nanoTime() - start);
        }
    }
}
