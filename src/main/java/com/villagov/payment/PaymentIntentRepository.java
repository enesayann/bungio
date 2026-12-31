package com.villagov.payment;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class PaymentIntentRepository {

    public record PaymentIntentRow(
            UUID id,
            UUID tenantId,
            UUID reservationId,
            PaymentKind kind,
            BigDecimal amountTry,
            PaymentMethod method,
            String providerTxId,
            PaymentStatus status,
            String failureReason,
            Instant settledAt,
            Instant createdAt,
            Instant updatedAt,
            UUID reversedIntentId) {

        public PaymentIntentRow(
                UUID id,
                UUID tenantId,
                UUID reservationId,
                PaymentKind kind,
                BigDecimal amountTry,
                PaymentMethod method,
                String providerTxId,
                PaymentStatus status,
                String failureReason,
                Instant settledAt,
                Instant createdAt,
                Instant updatedAt) {
            this(
                    id,
                    tenantId,
                    reservationId,
                    kind,
                    amountTry,
                    method,
                    providerTxId,
                    status,
                    failureReason,
                    settledAt,
                    createdAt,
                    updatedAt,
                    null);
        }
    }

    private final JdbcClient jdbc;

    public PaymentIntentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public PaymentIntentRow insert(
            UUID id,
            UUID tenantId,
            UUID reservationId,
            PaymentKind kind,
            BigDecimal amountTry,
            PaymentMethod method,
            String providerTxId,
            PaymentStatus status,
            Instant settledAt,
            Instant now) {
        return insert(
                id,
                tenantId,
                reservationId,
                kind,
                amountTry,
                method,
                providerTxId,
                status,
                settledAt,
                now,
                null);
    }

    public PaymentIntentRow insert(
            UUID id,
            UUID tenantId,
            UUID reservationId,
            PaymentKind kind,
            BigDecimal amountTry,
            PaymentMethod method,
            String providerTxId,
            PaymentStatus status,
            Instant settledAt,
            Instant now,
            UUID reversedIntentId) {
        jdbc.sql("""
                INSERT INTO payment_intents (
                    id, tenant_id, reservation_id, kind, amount_try, method, provider_tx_id,
                    status, settled_at, version, created_at, updated_at, reversed_intent_id
                ) VALUES (
                    :id, :tenantId, :resId, :kind, :amount, :method, :txId,
                    :status, :settledAt, 0, :now, :now, :reversedIntentId
                )
                """)
                .param("id", id)
                .param("tenantId", tenantId)
                .param("resId", reservationId)
                .param("kind", kind.name())
                .param("amount", amountTry)
                .param("method", method.name())
                .param("txId", providerTxId)
                .param("status", status.name())
                .param("settledAt", settledAt != null ? Timestamp.from(settledAt) : null)
                .param("now", Timestamp.from(now))
                .param("reversedIntentId", reversedIntentId)
                .update();
        return new PaymentIntentRow(
                id,
                tenantId,
                reservationId,
                kind,
                amountTry,
                method,
                providerTxId,
                status,
                null,
                settledAt,
                now,
                now,
                reversedIntentId);
    }

    public boolean isReversed(UUID intentId) {
        Integer cnt = jdbc.sql("""
                SELECT COUNT(*)
                  FROM payment_intents
                 WHERE reversed_intent_id = :id
                   AND kind = 'REVERSAL'
                   AND status = 'SUCCEEDED'
                """)
                .param("id", intentId)
                .query(Integer.class)
                .single();
        return cnt != null && cnt > 0;
    }

    public Optional<PaymentIntentRow> findByIdForUpdate(UUID id) {
        return jdbc.sql(baseSelect() + " WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query(this::mapRow)
                .optional();
    }

    public List<PaymentIntentRow> findByReservationId(UUID tenantId, UUID reservationId) {
        return jdbc.sql(baseSelect() + " WHERE tenant_id = :tenantId AND reservation_id = :resId ORDER BY created_at ASC")
                .param("tenantId", tenantId)
                .param("resId", reservationId)
                .query(this::mapRow)
                .list();
    }

    public List<PaymentIntentRow> findUnknownForTenant(UUID tenantId, int limit) {
        return jdbc.sql(baseSelect() + " WHERE tenant_id = :tenantId AND status = 'UNKNOWN' ORDER BY updated_at ASC LIMIT :limit")
                .param("tenantId", tenantId)
                .param("limit", limit)
                .query(this::mapRow)
                .list();
    }

    public boolean hasActivePendingOrUnknownIntent(UUID reservationId) {
        Integer cnt = jdbc.sql("""
                SELECT COUNT(*)
                  FROM payment_intents
                 WHERE reservation_id = :resId
                   AND status IN ('PENDING', 'UNKNOWN')
                """)
                .param("resId", reservationId)
                .query(Integer.class)
                .single();
        return cnt != null && cnt > 0;
    }

    public boolean hasInFlightNonRefundPayment(UUID reservationId) {
        Integer cnt = jdbc.sql("""
                SELECT COUNT(*)
                  FROM payment_intents
                 WHERE reservation_id = :resId
                   AND kind NOT IN ('REFUND', 'REVERSAL')
                   AND status IN ('PENDING', 'UNKNOWN')
                """)
                .param("resId", reservationId)
                .query(Integer.class)
                .single();
        return cnt != null && cnt > 0;
    }

    public BigDecimal sumSucceededNonRefundPayments(UUID reservationId) {
        return jdbc.sql("""
                SELECT COALESCE(SUM(CASE WHEN kind = 'REVERSAL' THEN -amount_try ELSE amount_try END), 0.00)
                  FROM payment_intents
                 WHERE reservation_id = :resId
                   AND kind <> 'REFUND'
                   AND status = 'SUCCEEDED'
                """)
                .param("resId", reservationId)
                .query(BigDecimal.class)
                .single()
                .setScale(2, RoundingMode.HALF_UP);
    }

    @Transactional
    public List<PaymentIntentRow> claimStalePendingPayments(
            Instant staleBefore, Instant now, Instant leaseUntil, int limit) {
        return jdbc.sql("""
                WITH due AS (
                    SELECT id
                      FROM payment_intents
                     WHERE kind NOT IN ('REFUND', 'REVERSAL')
                       AND status = 'PENDING'
                       AND updated_at <= :staleBefore
                       AND (locked_until IS NULL OR locked_until <= :now)
                     ORDER BY updated_at ASC
                     LIMIT :limit
                       FOR UPDATE SKIP LOCKED
                )
                UPDATE payment_intents pi
                   SET locked_until = :leaseUntil
                  FROM due
                 WHERE pi.id = due.id
                RETURNING pi.id, pi.tenant_id, pi.reservation_id, pi.kind, pi.amount_try, pi.method, pi.provider_tx_id,
                          pi.status, pi.failure_reason, pi.settled_at, pi.created_at, pi.updated_at, pi.reversed_intent_id
                """)
                .param("staleBefore", Timestamp.from(staleBefore))
                .param("now", Timestamp.from(now))
                .param("leaseUntil", Timestamp.from(leaseUntil))
                .param("limit", limit)
                .query(this::mapRow)
                .list();
    }

    @Transactional
    public List<PaymentIntentRow> claimUnknownIntents(Instant now, Instant leaseUntil, int limit) {
        return jdbc.sql("""
                WITH due AS (
                    SELECT id
                      FROM payment_intents
                     WHERE status = 'UNKNOWN'
                       AND (locked_until IS NULL OR locked_until <= :now)
                     ORDER BY updated_at ASC
                     LIMIT :limit
                       FOR UPDATE SKIP LOCKED
                )
                UPDATE payment_intents pi
                   SET locked_until = :leaseUntil
                  FROM due
                 WHERE pi.id = due.id
                RETURNING pi.id, pi.tenant_id, pi.reservation_id, pi.kind, pi.amount_try, pi.method, pi.provider_tx_id,
                          pi.status, pi.failure_reason, pi.settled_at, pi.created_at, pi.updated_at, pi.reversed_intent_id
                """)
                .param("now", Timestamp.from(now))
                .param("leaseUntil", Timestamp.from(leaseUntil))
                .param("limit", limit)
                .query(this::mapRow)
                .list();
    }

    @Transactional
    public List<PaymentIntentRow> claimPendingRefunds(Instant now, Instant leaseUntil, int limit) {
        return claimRetryableRefunds(now, now, leaseUntil, limit);
    }

    /**
     * Claims both PENDING refunds and transiently FAILED bank-channel refunds (bounded at version &lt; 5)
     * whose updated_at is older than or equal to retryBefore so declined refunds are retried safely.
     */
    @Transactional
    public List<PaymentIntentRow> claimRetryableRefunds(
            Instant retryBefore, Instant now, Instant leaseUntil, int limit) {
        return jdbc.sql("""
                WITH due AS (
                    SELECT id
                      FROM payment_intents
                     WHERE kind = 'REFUND'
                       AND (
                           status = 'PENDING'
                           OR (
                               method IN ('IBAN', 'POS')
                               AND status = 'FAILED'
                               AND version < 5
                               AND updated_at <= :retryBefore
                           )
                       )
                       AND (locked_until IS NULL OR locked_until <= :now)
                     ORDER BY created_at ASC
                     LIMIT :limit
                       FOR UPDATE SKIP LOCKED
                )
                UPDATE payment_intents pi
                   SET locked_until = :leaseUntil
                  FROM due
                 WHERE pi.id = due.id
                RETURNING pi.id, pi.tenant_id, pi.reservation_id, pi.kind, pi.amount_try, pi.method, pi.provider_tx_id,
                          pi.status, pi.failure_reason, pi.settled_at, pi.created_at, pi.updated_at, pi.reversed_intent_id
                """)
                .param("retryBefore", Timestamp.from(retryBefore))
                .param("now", Timestamp.from(now))
                .param("leaseUntil", Timestamp.from(leaseUntil))
                .param("limit", limit)
                .query(this::mapRow)
                .list();
    }

    public int transitionStatus(
            UUID id,
            PaymentStatus expectedStatus,
            PaymentStatus newStatus,
            Instant settledAt,
            String failureReason,
            Instant now) {
        return jdbc.sql("""
                UPDATE payment_intents
                   SET status = :newStatus,
                       settled_at = COALESCE(:settledAt, settled_at),
                       failure_reason = :reason,
                       locked_until = NULL,
                       version = version + 1,
                       updated_at = :now
                 WHERE id = :id AND status = :expectedStatus
                """)
                .param("newStatus", newStatus.name())
                .param("settledAt", settledAt != null ? Timestamp.from(settledAt) : null)
                .param("reason", failureReason)
                .param("now", Timestamp.from(now))
                .param("id", id)
                .param("expectedStatus", expectedStatus.name())
                .update();
    }

    public int markReversed(UUID intentId, Instant now) {
        return jdbc.sql("""
                UPDATE payment_intents
                   SET is_reversed = TRUE,
                       updated_at = :now
                 WHERE id = :id
                """)
                .param("id", intentId)
                .param("now", Timestamp.from(now))
                .update();
    }

    private String baseSelect() {
        return """
                SELECT id, tenant_id, reservation_id, kind, amount_try, method, provider_tx_id,
                       status, failure_reason, settled_at, created_at, updated_at, reversed_intent_id
                  FROM payment_intents
                """;
    }

    private PaymentIntentRow mapRow(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        Timestamp settled = rs.getTimestamp("settled_at");
        return new PaymentIntentRow(
                rs.getObject("id", UUID.class),
                rs.getObject("tenant_id", UUID.class),
                rs.getObject("reservation_id", UUID.class),
                PaymentKind.valueOf(rs.getString("kind")),
                rs.getBigDecimal("amount_try"),
                PaymentMethod.valueOf(rs.getString("method")),
                rs.getString("provider_tx_id"),
                PaymentStatus.valueOf(rs.getString("status")),
                rs.getString("failure_reason"),
                settled != null ? settled.toInstant() : null,
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant(),
                rs.getObject("reversed_intent_id", UUID.class));
    }
}
