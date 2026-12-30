package com.villagov.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.villagov.auth.AuthPrincipal;
import com.villagov.auth.TenantContext;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OutboxService {

    public record ClaimedEvent(
            UUID id,
            String aggregateType,
            UUID aggregateId,
            String eventType,
            String payloadJson,
            int attempts) {}

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public OutboxService(JdbcClient jdbc, ObjectMapper objectMapper, Clock clock) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public UUID enqueue(String aggregateType, UUID aggregateId, String eventType, Object payload) {
        UUID tenantId = null;
        try {
            tenantId = TenantContext.requireTenantId();
        } catch (Exception ignored) {
            AuthPrincipal p = TenantContext.currentPrincipalOrNull();
            if (p != null) {
                tenantId = p.tenantId();
            }
        }
        return enqueueForTenant(tenantId, aggregateType, aggregateId, eventType, payload);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public UUID enqueueForTenant(
            UUID tenantId, String aggregateType, UUID aggregateId, String eventType, Object payload) {
        UUID id = UUID.randomUUID();
        Instant now = clock.instant();
        String json;
        try {
            json = objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize outbox payload", e);
        }
        jdbc.sql("""
                INSERT INTO outbox_events (
                    id, tenant_id, aggregate_type, aggregate_id, event_type, payload,
                    status, attempts, next_attempt_at, created_at
                ) VALUES (
                    :id, :tenantId, :aggType, :aggId, :eventType, CAST(:payload AS jsonb),
                    'PENDING', 0, :now, :now
                )
                """)
                .param("id", id)
                .param("tenantId", tenantId)
                .param("aggType", aggregateType)
                .param("aggId", aggregateId)
                .param("eventType", eventType)
                .param("payload", json)
                .param("now", Timestamp.from(now))
                .update();
        return id;
    }

    @Transactional
    public List<ClaimedEvent> claimBatch(int limit, long leaseSeconds) {
        Instant now = clock.instant();
        Instant leaseUntil = now.plusSeconds(leaseSeconds);
        return jdbc.sql("""
                WITH due AS (
                    SELECT id
                      FROM outbox_events
                     WHERE (status = 'PENDING' AND next_attempt_at <= :now)
                        OR (status = 'PROCESSING' AND locked_until <= :now)
                     ORDER BY next_attempt_at ASC
                     LIMIT :limit
                       FOR UPDATE SKIP LOCKED
                )
                UPDATE outbox_events o
                   SET status = 'PROCESSING',
                       locked_until = :leaseUntil
                  FROM due
                 WHERE o.id = due.id
                RETURNING o.id, o.aggregate_type, o.aggregate_id, o.event_type, o.payload::text, o.attempts
                """)
                .param("now", Timestamp.from(now))
                .param("leaseUntil", Timestamp.from(leaseUntil))
                .param("limit", limit)
                .query((rs, rowNum) -> new ClaimedEvent(
                        rs.getObject("id", UUID.class),
                        rs.getString("aggregate_type"),
                        rs.getObject("aggregate_id", UUID.class),
                        rs.getString("event_type"),
                        rs.getString("payload"),
                        rs.getInt("attempts")))
                .list();
    }

    @Transactional
    public void markSent(UUID eventId) {
        jdbc.sql("""
                UPDATE outbox_events
                   SET status = 'SENT', locked_until = NULL, last_error = NULL
                 WHERE id = :id
                """)
                .param("id", eventId)
                .update();
    }

    @Transactional
    public void markFailed(UUID eventId, int currentAttempts, int maxAttempts, long backoffSeconds, String error) {
        int nextAttempts = currentAttempts + 1;
        String truncated = error != null && error.length() > 500 ? error.substring(0, 500) : error;
        if (nextAttempts >= maxAttempts) {
            jdbc.sql("""
                    UPDATE outbox_events
                       SET status = 'DEAD_LETTER',
                           attempts = :attempts,
                           locked_until = NULL,
                           last_error = :err
                     WHERE id = :id
                    """)
                    .param("attempts", nextAttempts)
                    .param("err", truncated)
                    .param("id", eventId)
                    .update();
        } else {
            Instant nextAt = clock.instant().plusSeconds(backoffSeconds);
            jdbc.sql("""
                    UPDATE outbox_events
                       SET status = 'PENDING',
                           attempts = :attempts,
                           next_attempt_at = :nextAt,
                           locked_until = NULL,
                           last_error = :err
                     WHERE id = :id
                    """)
                    .param("attempts", nextAttempts)
                    .param("nextAt", Timestamp.from(nextAt))
                    .param("err", truncated)
                    .param("id", eventId)
                    .update();
        }
    }
}
