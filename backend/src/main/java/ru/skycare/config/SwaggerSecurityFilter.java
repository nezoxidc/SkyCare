package ru.skycare.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Защита Swagger UI и OpenAPI (/swagger-ui*, /v3/api-docs*) через HTTP Basic Auth
 * и флаг SWAGGER_ENABLED (в профиле prod документация отключена полностью).
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SwaggerSecurityFilter extends OncePerRequestFilter {
    private static final String REALM = "Basic realm=\"SkyCare Backend API Docs\"";

    private final boolean enabled;
    private final String username;
    private final String password;

    public SwaggerSecurityFilter(
            @Value("${skycare.swagger.enabled:true}") boolean enabled,
            @Value("${skycare.swagger.username:swagger}") String username,
            @Value("${skycare.swagger.password:skycare-docs-dev}") String password) {
        this.enabled = enabled;
        this.username = username == null ? "" : username;
        this.password = password == null ? "" : password;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (path == null) return true;
        return !(path.equals("/swagger-ui.html")
                || path.equals("/swagger-ui")
                || path.startsWith("/swagger-ui/")
                || path.equals("/v3/api-docs")
                || path.startsWith("/v3/api-docs/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader("X-Robots-Tag", "noindex, nofollow");
        response.setHeader("Cache-Control", "no-store");

        if (!enabled) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"error\":{\"code\":\"NOT_FOUND\",\"message\":\"API documentation is disabled\"}}");
            return;
        }

        if (!isAuthorized(request.getHeader("Authorization"))) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setHeader("WWW-Authenticate", REALM);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"error\":{\"code\":\"UNAUTHORIZED\",\"message\":\"Требуется авторизация для доступа к Swagger\"}}");
            return;
        }

        chain.doFilter(request, response);
    }

    private boolean isAuthorized(String header) {
        if (password.isBlank()) {
            return false;
        }
        if (header == null || !header.startsWith("Basic ")) {
            return false;
        }
        String decoded;
        try {
            byte[] raw = Base64.getDecoder().decode(header.substring(6).trim());
            decoded = new String(raw, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return false;
        }
        int sep = decoded.indexOf(':');
        if (sep < 0) {
            return false;
        }
        String user = decoded.substring(0, sep);
        String pass = decoded.substring(sep + 1);
        return constantTimeEquals(user, username) && constantTimeEquals(pass, password);
    }

    private static boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(
                a.getBytes(StandardCharsets.UTF_8),
                b.getBytes(StandardCharsets.UTF_8));
    }
}
