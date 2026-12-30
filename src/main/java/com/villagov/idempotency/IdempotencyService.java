package com.villagov.idempotency;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.villagov.auth.TenantContext;
import com.villagov.common.ApiException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stripe-style idempotency guard backed by PostgreSQL UNIQUE (tenant_id, scope, idempotency_key).
 */
@Service
public class IdempotencyService {

    public record CachedResponse(int httpStatus, String responseBodyJson) {}

    public record AcquireResult(boolean replay, CachedResponse cachedResponse) {
        public static AcquireResult acquired() {
            return new AcquireResult(false, null);
        }

        public static AcquireResult replayed(int status, String body) {
            return new AcquireResult(true, new CachedResponse(status, body));
        }
    }

    private record ExistingRow(
            String requestHash,
            String status,
            Integer httpStatus,
            String responseBody,
            Instant updatedAt,
            Instant expiresAt) {}

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final long staleSeconds;
    private final long ttlHours;

    public IdempotencyService(
            JdbcClient jdbc,
            ObjectMapper objectMapper,
            Clock clock,
            @Value("${villagov.idempotency-stale-seconds:60}") long staleSeconds,
            @Value("${villagov.idempotency-ttl-hours:24}") long ttlHours) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.staleSeconds = staleSeconds;
        this.ttlHours = ttlHours;
    }

    public String hashPayload(Object payload) {
        try {
            byte[] json = objectMapper.writeValueAsBytes(payload);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(json));
        } catch (JsonProcessingException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("Failed to hash request payload", e);
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public AcquireResult acquire(String scope, String key, String requestHash) {
        validateKey(key);
        UUID tenantId = TenantContext.requireTenantId();
        Instant now = clock.instant();
        Instant expiresAt = now.plus(ttlHours, ChronoUnit.HOURS);

        int inserted = jdbc.sql("""
                INSERT INTO idempotency_keys (
                    id, tenant_id, scope, idempotency_key, request_hash, status, created_at, updated_at, expires_at
                ) VALUES (
                    :id, :tenantId, :scope, :key, :hash, 'IN_PROGRESS', :now, :now, :expiresAt
                )
                ON CONFLICT (tenant_id, scope, idempotency_key) DO NOTHING
                """)
                .param("id", UUID.randomUUID())
                .param("tenantId", tenantId)
                .param("scope", scope)
                .param("key", key)
                .param("hash", requestHash)
                .param("now", Timestamp.from(now))
                .param("expiresAt", Timestamp.from(expiresAt))
                .update();

        if (inserted == 1) {
            return AcquireResult.acquired();
        }

        ExistingRow existing = jdbc.sql("""
                SELECT request_hash, status, http_status, response_body::text, updated_at, expires_at
                  FROM idempotency_keys
                 WHERE tenant_id = :tenantId AND scope = :scope AND idempotency_key = :key
                   FOR UPDATE
                """)
                .param("tenantId", tenantId)
                .param("scope", scope)
                .param("key", key)
                .query((rs, rowNum) -> new ExistingRow(
                        rs.getString("request_hash"),
                        rs.getString("status"),
                        (Integer) rs.getObject("http_status"),
                        rs.getString("response_body"),
                        rs.getTimestamp("updated_at").toInstant(),
                        rs.getTimestamp("expires_at").toInstant()))
                .single();

        if (!existing.expiresAt().isAfter(now)) {
            jdbc.sql("""
                    UPDATE idempotency_keys
                       SET request_hash = :hash,
                           status = 'IN_PROGRESS',
                           http_status = NULL,
                           response_body = NULL,
                           created_at = :now,
                           updated_at = :now,
                           expires_at = :expiresAt
                     WHERE tenant_id = :tenantId AND scope = :scope AND idempotency_key = :key
                    """)
                    .param("hash", requestHash)
                    .param("now", Timestamp.from(now))
                    .param("expiresAt", Timestamp.from(expiresAt))
                    .param("tenantId", tenantId)
                    .param("scope", scope)
                    .param("key", key)
                    .update();
            return AcquireResult.acquired();
        }

        if (!existing.requestHash().equals(requestHash)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "IDEMPOTENCY_KEY_REUSED_WITH_DIFFERENT_PAYLOAD",
                    "Idempotency-Key was already used with a different request payload.");
        }

        if ("COMPLETED".equals(existing.status())) {
            return AcquireResult.replayed(
                    existing.httpStatus() != null ? existing.httpStatus() : 200,
                    existing.responseBody());
        }

        if (existing.updatedAt().plusSeconds(staleSeconds).isBefore(now)) {
            jdbc.sql("""
                    UPDATE idempotency_keys
                       SET updated_at = :now, expires_at = :expiresAt
                     WHERE tenant_id = :tenantId AND scope = :scope AND idempotency_key = :key
                    """)
                    .param("now", Timestamp.from(now))
                    .param("expiresAt", Timestamp.from(expiresAt))
                    .param("tenantId", tenantId)
                    .param("scope", scope)
                    .param("key", key)
                    .update();
            return AcquireResult.acquired();
        }

        throw new ApiException(
                HttpStatus.CONFLICT,
                "IDEMPOTENCY_IN_PROGRESS",
                "An identical request with this Idempotency-Key is currently being processed.",
                1);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void completeInCurrentTx(String scope, String key, int httpStatus, Object responseBody) {
        updateCompleted(TenantContext.requireTenantId(), scope, key, httpStatus, responseBody);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void complete(String scope, String key, int httpStatus, Object responseBody) {
        updateCompleted(TenantContext.requireTenantId(), scope, key, httpStatus, responseBody);
    }

    private void updateCompleted(UUID tenantId, String scope, String key, int httpStatus, Object responseBody) {
        String json = toJson(responseBody);
        jdbc.sql("""
                UPDATE idempotency_keys
                   SET status = 'COMPLETED',
                       http_status = :httpStatus,
                       response_body = CAST(:body AS jsonb),
                       updated_at = :now
                 WHERE tenant_id = :tenantId AND scope = :scope AND idempotency_key = :key
                """)
                .param("httpStatus", httpStatus)
                .param("body", json)
                .param("now", Timestamp.from(clock.instant()))
                .param("tenantId", tenantId)
                .param("scope", scope)
                .param("key", key)
                .update();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void release(String scope, String key) {
        UUID tenantId = TenantContext.requireTenantId();
        jdbc.sql("""
                DELETE FROM idempotency_keys
                 WHERE tenant_id = :tenantId AND scope = :scope AND idempotency_key = :key AND status = 'IN_PROGRESS'
                """)
                .param("tenantId", tenantId)
                .param("scope", scope)
                .param("key", key)
                .update();
    }

    @Transactional
    public int purgeExpired(Instant now, int limit) {
        return jdbc.sql("""
                DELETE FROM idempotency_keys
                 WHERE id IN (
                     SELECT id FROM idempotency_keys
                      WHERE expires_at <= :now
                      ORDER BY expires_at ASC
                      LIMIT :limit
                 )
                """)
                .param("now", Timestamp.from(now))
                .param("limit", limit)
                .update();
    }

    public <T> T deserialize(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to deserialize cached idempotent response", e);
        }
    }

    public String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize JSON", e);
        }
    }

    private void validateKey(String key) {
        if (key == null || key.isBlank() || key.length() > 128) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_IDEMPOTENCY_KEY",
                    "Idempotency-Key header is required and must be 1-128 characters.");
        }
    }

    public Optional<CachedResponse> findCompleted(String scope, String key) {
        UUID tenantId = TenantContext.requireTenantId();
        return jdbc.sql("""
                SELECT http_status, response_body::text
                  FROM idempotency_keys
                 WHERE tenant_id = :tenantId
                   AND scope = :scope
                   AND idempotency_key = :key
                   AND status = 'COMPLETED'
                   AND expires_at > :now
                """)
                .param("tenantId", tenantId)
                .param("scope", scope)
                .param("key", key)
                .param("now", Timestamp.from(clock.instant()))
                .query((rs, rowNum) -> new CachedResponse(rs.getInt("http_status"), rs.getString("response_body")))
                .optional();
    }
}
