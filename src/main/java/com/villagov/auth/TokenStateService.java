package com.villagov.auth;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Short-TTL Redis cache for user {@code (active, token_version)} state so {@link AuthFilter}
 * avoids hitting PostgreSQL on every authenticated request while still revoking tokens immediately
 * when {@link AuthService#changePassword} commits.
 *
 * <p>PostgreSQL remains the source of truth: on cache miss, malformed entry, or Redis outage,
 * this service falls back directly to PostgreSQL.
 */
@Service
public class TokenStateService {

    private static final Logger log = LoggerFactory.getLogger(TokenStateService.class);
    private static final Duration CACHE_TTL = Duration.ofSeconds(60);

    private record TokenState(boolean active, int tokenVersion) {}

    private final StringRedisTemplate redis;
    private final JdbcClient jdbc;

    public TokenStateService(StringRedisTemplate redis, JdbcClient jdbc) {
        this.redis = redis;
        this.jdbc = jdbc;
    }

    public boolean isTokenCurrent(UUID userId, int expectedVersion) {
        String key = cacheKey(userId);
        TokenState cached = readCache(key);
        if (cached != null) {
            return cached.active() && cached.tokenVersion() == expectedVersion;
        }

        Optional<TokenState> dbState = jdbc.sql("SELECT active, token_version FROM users WHERE id = :id")
                .param("id", userId)
                .query((rs, rowNum) -> new TokenState(rs.getBoolean("active"), rs.getInt("token_version")))
                .optional();
        if (dbState.isEmpty()) {
            return false;
        }

        TokenState state = dbState.get();
        writeCache(key, state);
        return state.active() && state.tokenVersion() == expectedVersion;
    }

    public void evictAfterCommit(UUID userId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    evictNow(userId);
                }
            });
        } else {
            evictNow(userId);
        }
    }

    private void evictNow(UUID userId) {
        try {
            redis.delete(cacheKey(userId));
        } catch (Exception ex) {
            log.warn("Token state cache eviction failed for {}: {}", userId, ex.getMessage());
        }
    }

    private TokenState readCache(String key) {
        try {
            String raw = redis.opsForValue().get(key);
            if (raw == null || raw.length() < 3 || raw.charAt(1) != ':') {
                return null;
            }
            char activeFlag = raw.charAt(0);
            if (activeFlag != '1' && activeFlag != '0') {
                return null;
            }
            int version = Integer.parseInt(raw.substring(2));
            return new TokenState(activeFlag == '1', version);
        } catch (Exception ex) {
            log.warn("Token state cache read failed, falling back to PostgreSQL: {}", ex.getMessage());
            return null;
        }
    }

    private void writeCache(String key, TokenState state) {
        try {
            String encoded = (state.active() ? "1:" : "0:") + state.tokenVersion();
            redis.opsForValue().set(key, encoded, CACHE_TTL);
        } catch (Exception ex) {
            log.warn("Token state cache write failed: {}", ex.getMessage());
        }
    }

    private String cacheKey(UUID userId) {
        return "villagov:user:ts:" + userId;
    }
}
