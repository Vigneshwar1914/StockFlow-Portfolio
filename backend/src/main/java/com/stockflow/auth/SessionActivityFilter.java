package com.stockflow.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** Advances idle time only after a successful authenticated business API request. */
public final class SessionActivityFilter extends OncePerRequestFilter {
    private final AuthenticationSessionService sessions;

    public SessionActivityFilter(AuthenticationSessionService sessions) {
        this.sessions = sessions;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        chain.doFilter(request, response);
        String path = request.getServletPath();
        if (response.getStatus() >= HttpServletResponse.SC_OK && response.getStatus() < HttpServletResponse.SC_MULTIPLE_CHOICES
                && path.startsWith("/api/") && !path.startsWith("/api/auth/")) {
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            if (authentication != null && authentication.isAuthenticated()
                    && authentication.getPrincipal() instanceof Jwt principal) {
                sessions.recordBusinessActivity(principal,
                        "true".equalsIgnoreCase(request.getHeader("X-StockFlow-User-Activity")));
            }
        }
    }
}
