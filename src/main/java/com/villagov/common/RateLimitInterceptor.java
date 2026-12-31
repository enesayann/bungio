package com.villagov.common;

import com.villagov.auth.AuthPrincipal;
import com.villagov.auth.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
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
    private final List<TrustedProxyMatcher> trustedProxies;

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
                .map(TrustedProxyMatcher::parse)
                .toList();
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

        if ("/api/v1/auth/login".equals(path)
                || "/api/v1/auth/register".equals(path)
                || "/api/v1/auth/google".equals(path)
                || "/api/v1/auth/refresh".equals(path)) {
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
        if (remoteAddr != null && isTrustedProxy(remoteAddr)) {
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
                    if (!isTrustedProxy(candidate)) {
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

    private boolean isTrustedProxy(String address) {
        if (address == null || address.isBlank() || trustedProxies.isEmpty()) {
            return false;
        }
        String trimmed = address.trim();
        for (TrustedProxyMatcher matcher : trustedProxies) {
            if (matcher.matches(trimmed)) {
                return true;
            }
        }
        return false;
    }

    private static final class TrustedProxyMatcher {
        private final String exactLiteral;
        private final byte[] networkBytes;
        private final int prefixBits;

        private TrustedProxyMatcher(String exactLiteral, byte[] networkBytes, int prefixBits) {
            this.exactLiteral = exactLiteral;
            this.networkBytes = networkBytes;
            this.prefixBits = prefixBits;
        }

        static TrustedProxyMatcher parse(String spec) {
            int slash = spec.indexOf('/');
            if (slash < 0) {
                try {
                    byte[] bytes = parseIpLiteral(spec);
                    return new TrustedProxyMatcher(spec, bytes, bytes.length * 8);
                } catch (IllegalArgumentException ex) {
                    return new TrustedProxyMatcher(spec, null, 0);
                }
            }
            String ipPart = spec.substring(0, slash).trim();
            String bitsPart = spec.substring(slash + 1).trim();
            byte[] netBytes = parseIpLiteral(ipPart);
            int bits = Integer.parseInt(bitsPart);
            int maxBits = netBytes.length * 8;
            if (bits < 0 || bits > maxBits) {
                throw new IllegalArgumentException("Invalid CIDR prefix length in trusted proxy: " + spec);
            }
            return new TrustedProxyMatcher(null, netBytes, bits);
        }

        boolean matches(String candidate) {
            if (exactLiteral != null && exactLiteral.equals(candidate)) {
                return true;
            }
            if (networkBytes == null) {
                return false;
            }
            try {
                byte[] candidateBytes = parseIpLiteral(candidate);
                if (candidateBytes.length != networkBytes.length) {
                    return false;
                }
                int fullBytes = prefixBits / 8;
                int remainingBits = prefixBits % 8;
                for (int i = 0; i < fullBytes; i++) {
                    if (candidateBytes[i] != networkBytes[i]) {
                        return false;
                    }
                }
                if (remainingBits > 0) {
                    int mask = (0xFF << (8 - remainingBits)) & 0xFF;
                    return (candidateBytes[fullBytes] & mask) == (networkBytes[fullBytes] & mask);
                }
                return true;
            } catch (IllegalArgumentException ex) {
                return false;
            }
        }

        private static byte[] parseIpLiteral(String literal) {
            if (literal == null || literal.isBlank()) {
                throw new IllegalArgumentException("Blank IP literal");
            }
            // Reject hostnames so no DNS lookup ever happens on request headers.
            String s = literal.trim();
            if (!s.matches("[0-9a-fA-F:.]+")) {
                throw new IllegalArgumentException("Non-numeric IP literal: " + literal);
            }
            try {
                return InetAddress.getByName(s).getAddress();
            } catch (UnknownHostException ex) {
                throw new IllegalArgumentException("Invalid IP literal: " + literal, ex);
            }
        }
    }
}
