package com.villagov.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.villagov.common.ApiException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class AuthFilter extends OncePerRequestFilter {

    private record TokenState(boolean active, int tokenVersion) {}

    private final JwtService jwtService;
    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;

    public AuthFilter(JwtService jwtService, JdbcClient jdbc, ObjectMapper objectMapper) {
        this.jwtService = jwtService;
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        try {
            if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
                filterChain.doFilter(request, response);
                return;
            }

            String path = request.getRequestURI();
            if (!path.startsWith("/api/") || isPublicApiPath(path)) {
                filterChain.doFilter(request, response);
                return;
            }

            String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                writeProblem(
                        response,
                        HttpStatus.UNAUTHORIZED,
                        "AUTHENTICATION_REQUIRED",
                        "Authorization: Bearer <token> header is required.");
                return;
            }

            AuthPrincipal principal;
            try {
                principal = jwtService.verify(authHeader.substring(7).trim());
            } catch (ApiException ex) {
                writeProblem(response, ex.getStatus(), ex.getCode(), ex.getMessage());
                return;
            }

            if (!isTokenCurrent(principal.userId(), principal.tokenVersion())) {
                writeProblem(
                        response,
                        HttpStatus.UNAUTHORIZED,
                        "TOKEN_REVOKED",
                        "Session token has been revoked. Please sign in again.");
                return;
            }

            if (!isRoleAllowed(path, principal.role())) {
                writeProblem(
                        response,
                        HttpStatus.FORBIDDEN,
                        "INSUFFICIENT_ROLE",
                        "Role " + principal.role() + " is not authorized to access " + path);
                return;
            }

            TenantContext.setPrincipal(principal);
            filterChain.doFilter(request, response);
        } finally {
            TenantContext.clear();
        }
    }

    private boolean isTokenCurrent(UUID userId, int tokenVersion) {
        Optional<TokenState> state = jdbc.sql("SELECT active, token_version FROM users WHERE id = :id")
                .param("id", userId)
                .query((rs, rowNum) -> new TokenState(rs.getBoolean("active"), rs.getInt("token_version")))
                .optional();
        return state.isPresent() && state.get().active() && state.get().tokenVersion() == tokenVersion;
    }

    private boolean isPublicApiPath(String path) {
        return "/api/v1/auth/register".equals(path)
                || "/api/v1/auth/login".equals(path)
                || path.startsWith("/api/v1/public/");
    }

    private boolean isRoleAllowed(String path, UserRole role) {
        if ("/api/v1/auth/me".equals(path) || "/api/v1/auth/change-password".equals(path)) {
            return role == UserRole.OPERATOR || role == UserRole.OWNER;
        }
        if (path.startsWith("/api/v1/owner/") || "/api/v1/owner".equals(path)) {
            return role == UserRole.OWNER;
        }
        return role == UserRole.OPERATOR;
    }

    private void writeProblem(
            HttpServletResponse response, HttpStatus status, String code, String detail) throws IOException {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(status, detail);
        pd.setTitle(code);
        pd.setType(URI.create("https://villagov.local/errors/" + code.toLowerCase()));
        pd.setProperty("code", code);
        pd.setProperty("timestamp", Instant.now().toString());
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(), pd);
    }
}
