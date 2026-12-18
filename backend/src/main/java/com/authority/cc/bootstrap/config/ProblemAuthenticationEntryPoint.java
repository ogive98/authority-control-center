package com.authority.cc.bootstrap.config;

import com.authority.cc.shared.request.CorrelationContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;

public class ProblemAuthenticationEntryPoint implements AuthenticationEntryPoint {

    @Override
    public void commence(
            HttpServletRequest request, HttpServletResponse response, AuthenticationException authException)
            throws IOException {
        write(response, request, HttpStatus.UNAUTHORIZED, "CC.SESSION_REQUIRED", "Authentication required");
    }

    public static void write(
            HttpServletResponse response, HttpServletRequest request, HttpStatus status, String code, String detail)
            throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(status.value());
        response.setContentType("application/problem+json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        String traceId = CorrelationContext.currentId();
        StringBuilder json = new StringBuilder();
        json.append('{');
        json.append("\"type\":\"")
                .append("urn:authority-cc:problem:")
                .append(code.toLowerCase(java.util.Locale.ROOT).replace('_', '-'))
                .append("\",");
        json.append("\"title\":\"").append(status.getReasonPhrase()).append("\",");
        json.append("\"status\":").append(status.value()).append(',');
        json.append("\"detail\":\"").append(detail).append("\",");
        json.append("\"code\":\"").append(code).append("\",");
        if (traceId != null) {
            json.append("\"traceId\":\"").append(traceId).append("\",");
        }
        json.append("\"instance\":\"").append(request.getRequestURI()).append("\"}");
        response.getWriter().write(json.toString());
    }
}
