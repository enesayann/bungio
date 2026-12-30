package com.villagov.common;

import java.time.Clock;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Redis-backed fixed-window rate limiter. Fails open if Redis is temporarily unreachable
 * because Redis is a supporting layer, never the consistency source of truth.
 */
@Component
public class RedisRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RedisRateLimiter.class);

    private final StringRedisTemplate redis;
    private final Clock clock;
    private final boolean enabled;
    private final int requestsPerMinute;

    public RedisRateLimiter(
            StringRedisTemplate redis,
            Clock clock,
            @Value("${villagov.rate-limit.enabled:true}") boolean enabled,
            @Value("${villagov.rate-limit.requests-per-minute:120}") int requestsPerMinute) {
        this.redis = redis;
        this.clock = clock;
        this.enabled = enabled;
        this.requestsPerMinute = requestsPerMinute;
    }

    public boolean allow(String clientKey) {
        return allowWindow(clientKey, requestsPerMinute, Duration.ofMinutes(1));
    }

    public boolean allow(String clientKey, int limitPerMinute) {
        return allowWindow(clientKey, limitPerMinute, Duration.ofMinutes(1));
    }

    public boolean allowWindow(String clientKey, int limit, Duration window) {
        if (!enabled) {
            return true;
        }
        long windowSeconds = Math.max(1L, window.toSeconds());
        long bucket = clock.instant().getEpochSecond() / windowSeconds;
        String key = "villagov:rl:" + windowSeconds + "s:" + clientKey + ":" + bucket;
        try {
            Long count = redis.opsForValue().increment(key);
            if (count != null && count == 1L) {
                redis.expire(key, Duration.ofSeconds(windowSeconds + 5));
            }
            return count == null || count <= limit;
        } catch (Exception ex) {
            log.warn("Redis rate limiter unavailable, failing open: {}", ex.getMessage());
            return true;
        }
    }
}
