package com.authority.cc.identity.infrastructure.http;

import com.authority.cc.identity.application.SessionContext;
import com.authority.cc.identity.application.SessionService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

public class SessionAuthFilter extends OncePerRequestFilter {

    private final SessionService sessions;

    public SessionAuthFilter(SessionService sessions) {
        this.sessions = sessions;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        SecurityContextHolder.clearContext();
        sessions.readSessionToken(request)
                .flatMap(sessions::authenticate)
                .ifPresentOrElse(
                        session -> {
                            request.setAttribute(SessionContext.ATTRIBUTE, session);
                            List<SimpleGrantedAuthority> authorities = session.principal().roles().stream()
                                    .map(role -> new SimpleGrantedAuthority("ROLE_" + role.name()))
                                    .toList();
                            SecurityContextHolder.getContext()
                                    .setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                                            session.principal(), null, authorities));
                        },
                        () -> request.removeAttribute(SessionContext.ATTRIBUTE));
        chain.doFilter(request, response);
    }
}
