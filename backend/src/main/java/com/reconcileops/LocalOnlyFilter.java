package com.reconcileops;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.net.URI;
import java.util.Set;

@Component
public class LocalOnlyFilter extends OncePerRequestFilter {
    private static final Set<String> HOSTS = Set.of("localhost", "127.0.0.1", "[::1]", "::1");
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Cache-Control", "no-store");
        String origin = request.getHeader("Origin");
        boolean validOrigin = true;
        if (origin != null) {
            try {
                URI uri = URI.create(origin);
                validOrigin = Set.of("http", "https").contains(uri.getScheme()) && HOSTS.contains(uri.getHost())
                    && (uri.getPort() == 5190 || uri.getPort() == request.getLocalPort());
            } catch (RuntimeException e) { validOrigin = false; }
        }
        if (!HOSTS.contains(request.getServerName()) || !validOrigin || (origin == null && "cross-site".equals(request.getHeader("Sec-Fetch-Site")))) {
            response.setStatus(403);
            response.setContentType("application/json");
            response.getWriter().write("{\"message\":\"This prototype accepts local workspace requests only.\",\"issues\":[]}");
            return;
        }
        chain.doFilter(request, response);
    }
}
