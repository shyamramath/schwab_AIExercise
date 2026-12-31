package com.schwab.urlshortener.config;

import com.schwab.urlshortener.service.RateLimiterService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * Applies a per-client-IP token bucket to mutating API calls so a single caller
 * cannot exhaust resources (e.g. spamming URL creation or redirects).
 */
@Component
public class RateLimitFilter extends HttpFilter {

    private final RateLimiterService rateLimiterService;

    public RateLimitFilter(RateLimiterService rateLimiterService) {
        this.rateLimiterService = rateLimiterService;
    }

    @Override
    protected void doFilter(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        String path = request.getRequestURI();
        if (path.startsWith("/api/urls") || isRedirectPath(path)) {
            String clientKey = clientKeyFor(request);
            if (!rateLimiterService.tryConsume(clientKey)) {
                response.setStatus(429);
                response.setContentType("application/json");
                response.getWriter().write("{\"error\":\"Too Many Requests\",\"message\":\"Rate limit exceeded\"}");
                return;
            }
        }
        chain.doFilter(request, response);
    }

    private boolean isRedirectPath(String path) {
        return path.matches("^/[A-Za-z0-9_-]{3,32}$");
    }

    private String clientKeyFor(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
