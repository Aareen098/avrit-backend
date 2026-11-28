package com.hireflow.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

// Limits repeated POSTs to sensitive endpoints, per client IP. In memory: fine for one server.
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RateLimitFilter extends OncePerRequestFilter {

    private record Rule(String prefix, int max, long windowMs) {}

    private static final List<Rule> RULES = List.of(
            new Rule("/auth/login", 10, 5 * 60_000L),
            new Rule("/auth/register", 5, 60 * 60_000L),
            new Rule("/auth/forgot", 5, 60 * 60_000L),
            new Rule("/auth/reset", 10, 15 * 60_000L),
            new Rule("/auth/verify", 10, 10 * 60_000L),
            new Rule("/auth/google", 20, 5 * 60_000L));

    private final Map<String, long[]> hits = new ConcurrentHashMap<>(); // key -> {windowStart, count}

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        if ("POST".equals(req.getMethod())) {
            String path = req.getServletPath();
            for (Rule r : RULES) {
                if (path.startsWith(r.prefix())) {
                    if (!allow(r.prefix() + "|" + clientIp(req), r)) {
                        res.setStatus(429);
                        res.setHeader("Retry-After", "60");
                        res.setContentType("application/json");
                        res.getWriter().write("{\"message\":\"Too many attempts. Please try again later.\"}");
                        return;
                    }
                    break;
                }
            }
        }
        chain.doFilter(req, res);
    }

    private boolean allow(String key, Rule r) {
        long now = System.currentTimeMillis();
        if (hits.size() > 10_000) hits.values().removeIf(v -> now - v[0] > 3_600_000L); // keep memory small
        long[] w = hits.compute(key, (k, v) -> {
            if (v == null || now - v[0] >= r.windowMs()) return new long[] {now, 1};
            v[1]++;
            return v;
        });
        return w[1] <= r.max();
    }

    private String clientIp(HttpServletRequest req) {
        String xff = req.getHeader("X-Forwarded-For"); // Render puts the real client IP here
        return (xff != null && !xff.isBlank()) ? xff.split(",")[0].trim() : req.getRemoteAddr();
    }
}