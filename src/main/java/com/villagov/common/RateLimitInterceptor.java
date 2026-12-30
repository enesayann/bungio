package com.villagov.common;

import com.villagov.auth.AuthPrincipal;
import com.villagov.auth.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Tiered rate-limit interceptor that never trusts client-supplied X-Client-Id headers.
 * Reads X-Forwarded-For from right to left strictly when the immediate socket peer is a configured trusted proxy,
 * selecting the rightmost hop that is not itself a trusted proxy to prevent spoofed leftmost entries.
 */
@Component
public class RateLimitInterceptor implements HandlerInterceptor {

    private final RedisRateLimiter rateLimiter;
    private final int defaultRpm;
    private final int authRpm;
    private final int publicRpm;
    private final int publicHoldsPerHour;
    private final Set<String> trustedProxies;

    public RateLimitInterceptor(
            RedisRateLimiter rateLimiter,
            @Value("${villagov.rate-limit.requests-per-minute:120}") int defaultRpm,
            @Value("${villagov.rate-limit.auth-requests-per-minute:20}") int authRpm,
            @Value("${villagov.rate-limit.public-requests-per-minute:30}") int publicRpm,
            @Value("${villagov.rate-limit.public-holds-per-hour:5}") int publicHoldsPerHour,
            @Value("${villagov.rate-limit.trusted-proxies:}") String trustedProxiesCsv) {
        this.rateLimiter = rateLimiter;
        this.defaultRpm = defaultRpm;
        this.authRpm = authRpm;
        this.publicRpm = publicRpm;
        this.publicHoldsPerHour = publicHoldsPerHour;
        this.trustedProxies = Arrays.stream(trustedProxiesCsv.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }

        String path = request.getRequestURI();
        String clientIp = resolveClientIp(request);

        if ("POST".equalsIgnoreCase(request.getMethod())
                && path.startsWith("/api/v1/public/properties/")
                && path.endsWith("/holds")) {
            if (!rateLimiter.allowWindow("pub-hold-hr:" + clientIp, publicHoldsPerHour, Duration.ofHours(1))) {
                throw new ApiException(
                        HttpStatus.TOO_MANY_REQUESTS,
                        "RATE_LIMIT_EXCEEDED",
                        "Hourly public hold limit exceeded. Please try again later.",
                        60);
            }
        }

        String key;
        int limit;

        if ("/api/v1/auth/login".equals(path) || "/api/v1/auth/register".equals(path)) {
            key = "auth:" + clientIp;
            limit = authRpm;
        } else if (path.startsWith("/api/v1/public/")) {
            key = "pub:" + clientIp;
            limit = publicRpm;
        } else {
            AuthPrincipal principal = TenantContext.currentPrincipalOrNull();
            key = (principal != null) ? "tenant:" + principal.tenantId() : "ip:" + clientIp;
            limit = defaultRpm;
        }

        if (!rateLimiter.allow(key, limit)) {
            throw new ApiException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "RATE_LIMIT_EXCEEDED",
                    "Too many requests. Please retry shortly.",
                    5);
        }
        return true;
    }

    String resolveClientIp(HttpServletRequest request) {
        String remoteAddr = request.getRemoteAddr();
        if (remoteAddr != null && trustedProxies.contains(remoteAddr)) {
            String xff = request.getHeader("X-Forwarded-For");
            if (xff != null && !xff.isBlank()) {
                String[] parts = xff.split(",");
                String leftmost = null;
                for (int i = parts.length - 1; i >= 0; i--) {
                    String candidate = parts[i].trim();
                    if (candidate.isEmpty()) {
                        continue;
                    }
                    leftmost = candidate;
                    if (!trustedProxies.contains(candidate)) {
                        return candidate;
                    }
                }
                if (leftmost != null) {
                    return leftmost;
                }
            }
            String realIp = request.getHeader("X-Real-IP");
            if (realIp != null && !realIp.isBlank()) {
                return realIp.trim();
            }
        }
        return remoteAddr != null ? remoteAddr : "unknown";
    }
}
