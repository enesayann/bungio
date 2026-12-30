package com.villagov.payment;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class PaymentIntentRepository {

    public record PaymentIntentRow(
            UUID id,
            UUID reservationId,
            PaymentKind kind,
            BigDecimal amountTry,
            PaymentMethod method,
            String providerTxId,
            PaymentStatus status,
            String failureReason,
            Instant settledAt,
            Instant createdAt,
            Instant updatedAt) {}

    private final JdbcClient jdbc;

    public PaymentIntentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public PaymentIntentRow insert(
            UUID id,
            UUID reservationId,
            PaymentKind kind,
            BigDecimal amountTry,
            PaymentMethod method,
            String providerTxId,
            PaymentStatus status,
            Instant settledAt,
            Instant now) {
        jdbc.sql("""
                INSERT INTO payment_intents (
                    id, reservation_id, kind, amount_try, method, provider_tx_id,
                    status, settled_at, version, created_at, updated_at
                ) VALUES (
                    :id, :resId, :kind, :amount, :method, :txId,
                    :status, :settledAt, 0, :now, :now
                )
                """)
                .param("id", id)
                .param("resId", reservationId)
                .param("kind", kind.name())
                .param("amount", amountTry)
                .param("method", method.name())
                .param("txId", providerTxId)
                .param("status", status.name())
                .param("settledAt", settledAt != null ? Timestamp.from(settledAt) : null)
                .param("now", Timestamp.from(now))
                .update();
        return new PaymentIntentRow(
                id, reservationId, kind, amountTry, method, providerTxId, status, null, settledAt, now, now);
    }

    public Optional<PaymentIntentRow> findByIdForUpdate(UUID id) {
        return jdbc.sql(baseSelect() + " WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query(this::mapRow)
                .optional();
    }

    public List<PaymentIntentRow> findByReservationId(UUID reservationId) {
        return jdbc.sql(baseSelect() + " WHERE reservation_id = :resId ORDER BY created_at ASC")
                .param("resId", reservationId)
                .query(this::mapRow)
                .list();
    }

    public List<PaymentIntentRow> findUnknownIntents(int limit) {
        return jdbc.sql(baseSelect() + " WHERE status = 'UNKNOWN' ORDER BY updated_at ASC LIMIT :limit")
                .param("limit", limit)
                .query(this::mapRow)
                .list();
    }

    public List<PaymentIntentRow> findPendingRefunds(int limit) {
        return jdbc.sql(baseSelect()
                        + " WHERE kind = 'REFUND' AND status = 'PENDING' ORDER BY created_at ASC LIMIT :limit")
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

    private String baseSelect() {
        return """
                SELECT id, reservation_id, kind, amount_try, method, provider_tx_id,
                       status, failure_reason, settled_at, created_at, updated_at
                  FROM payment_intents
                """;
    }

    private PaymentIntentRow mapRow(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        Timestamp settled = rs.getTimestamp("settled_at");
        return new PaymentIntentRow(
                rs.getObject("id", UUID.class),
                rs.getObject("reservation_id", UUID.class),
                PaymentKind.valueOf(rs.getString("kind")),
                rs.getBigDecimal("amount_try"),
                PaymentMethod.valueOf(rs.getString("method")),
                rs.getString("provider_tx_id"),
                PaymentStatus.valueOf(rs.getString("status")),
                rs.getString("failure_reason"),
                settled != null ? settled.toInstant() : null,
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }
}
