package com.villagov.reservation;

import com.villagov.reservation.ReservationDtos.PaymentIntentSummary;
import com.villagov.reservation.ReservationDtos.ReservationResponse;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class ReservationRepository {

    public record ExpiredHoldRow(UUID id, UUID tenantId, UUID propertyId) {}

    public record ReservationWithTenant(UUID tenantId, ReservationResponse reservation) {}

    private final JdbcClient jdbc;

    public ReservationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void lockPropertyForBooking(UUID propertyId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))")
                .param("key", propertyId.toString())
                .query(Object.class)
                .optional();
    }

    /**
     * Transaction-scoped advisory lock per (tenant, normalized phone) so concurrent public hold
     * requests using different Idempotency-Keys cannot race past the active hold limit.
     * Always acquire this BEFORE lockPropertyForBooking to keep lock ordering deadlock-free.
     */
    public void lockTenantPhoneForHold(UUID tenantId, String last10Digits) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))")
                .param("key", "hold-phone:" + tenantId + ":" + last10Digits)
                .query(Object.class)
                .optional();
    }

    public ReservationResponse insertHold(
            UUID id,
            UUID tenantId,
            UUID propertyId,
            String publicToken,
            String guestName,
            String guestPhone,
            BookingChannel channel,
            BigDecimal agencyCommissionRatio,
            LocalDate checkIn,
            LocalDate checkOut,
            BigDecimal totalAmountTry,
            BigDecimal cancelDepositRatio,
            String notes,
            Instant holdExpiresAt,
            Instant now) {
        jdbc.sql("""
                INSERT INTO reservations (
                    id, tenant_id, property_id, public_token, guest_name, guest_phone, channel,
                    agency_commission_ratio, stay_period, status, total_amount_try, deposit_amount_try,
                    cancel_deposit_ratio, notes, hold_expires_at, version, created_at, updated_at
                ) VALUES (
                    :id, :tenantId, :propertyId, :publicToken, :guestName, :guestPhone, :channel,
                    :commissionRatio, daterange(:checkIn, :checkOut, '[)'), 'HOLD', :total, NULL,
                    :cancelDepositRatio, :notes, :holdExpiresAt, 0, :now, :now
                )
                """)
                .param("id", id)
                .param("tenantId", tenantId)
                .param("propertyId", propertyId)
                .param("publicToken", publicToken)
                .param("guestName", guestName)
                .param("guestPhone", guestPhone)
                .param("channel", channel.name())
                .param("commissionRatio", agencyCommissionRatio)
                .param("checkIn", Date.valueOf(checkIn))
                .param("checkOut", Date.valueOf(checkOut))
                .param("total", totalAmountTry)
                .param("cancelDepositRatio", cancelDepositRatio)
                .param("notes", notes)
                .param("holdExpiresAt", Timestamp.from(holdExpiresAt))
                .param("now", Timestamp.from(now))
                .update();
        BigDecimal zero = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        return new ReservationResponse(
                id,
                propertyId,
                publicToken,
                guestName,
                guestPhone,
                channel,
                agencyCommissionRatio,
                checkIn,
                checkOut,
                ReservationStatus.HOLD,
                totalAmountTry,
                zero,
                totalAmountTry,
                cancelDepositRatio,
                notes,
                holdExpiresAt,
                now,
                now);
    }

    public Optional<ReservationResponse> findById(UUID tenantId, UUID id) {
        return jdbc.sql(baseSelect() + " WHERE r.id = :id AND r.tenant_id = :tenantId")
                .param("id", id)
                .param("tenantId", tenantId)
                .query(this::mapRow)
                .optional();
    }

    public Optional<ReservationResponse> findByIdForUpdate(UUID tenantId, UUID id) {
        return jdbc.sql(baseSelect() + " WHERE r.id = :id AND r.tenant_id = :tenantId FOR UPDATE OF r")
                .param("id", id)
                .param("tenantId", tenantId)
                .query(this::mapRow)
                .optional();
    }

    public Optional<ReservationWithTenant> findByPublicToken(String publicToken) {
        return jdbc.sql(baseSelect() + " WHERE r.public_token = :token")
                .param("token", publicToken)
                .query((rs, rowNum) -> new ReservationWithTenant(
                        rs.getObject("tenant_id", UUID.class), mapRow(rs, rowNum)))
                .optional();
    }

    public List<ReservationResponse> search(
            UUID tenantId,
            UUID propertyId,
            ReservationStatus status,
            LocalDate from,
            LocalDate to,
            String queryText,
            int limit) {
        StringBuilder sql = new StringBuilder(baseSelect()).append(" WHERE r.tenant_id = :tenantId");
        Map<String, Object> params = new HashMap<>();
        params.put("tenantId", tenantId);

        if (propertyId != null) {
            sql.append(" AND r.property_id = :propertyId");
            params.put("propertyId", propertyId);
        }
        if (status != null) {
            sql.append(" AND r.status = :status");
            params.put("status", status.name());
        }
        if (from != null && to != null && to.isAfter(from)) {
            sql.append(" AND r.stay_period && daterange(:fromDate, :toDate, '[)')");
            params.put("fromDate", Date.valueOf(from));
            params.put("toDate", Date.valueOf(to));
        } else {
            if (from != null) {
                sql.append(" AND upper(r.stay_period) > :fromDate");
                params.put("fromDate", Date.valueOf(from));
            }
            if (to != null) {
                sql.append(" AND lower(r.stay_period) < :toDate");
                params.put("toDate", Date.valueOf(to));
            }
        }
        if (queryText != null && !queryText.isBlank()) {
            sql.append(" AND (LOWER(r.guest_name) LIKE :q OR LOWER(r.guest_phone) LIKE :q)");
            params.put("q", "%" + queryText.trim().toLowerCase() + "%");
        }
        sql.append(" ORDER BY r.created_at DESC LIMIT :limit");
        params.put("limit", Math.max(1, Math.min(limit, 500)));

        var spec = jdbc.sql(sql.toString());
        for (Map.Entry<String, Object> entry : params.entrySet()) {
            spec = spec.param(entry.getKey(), entry.getValue());
        }
        return spec.query(this::mapRow).list();
    }

    public int updateStatus(
            UUID tenantId, UUID id, ReservationStatus expectedStatus, ReservationStatus newStatus, Instant now) {
        return jdbc.sql("""
                UPDATE reservations
                   SET status = :newStatus,
                       version = version + 1,
                       updated_at = :now
                 WHERE id = :id AND tenant_id = :tenantId AND status = :expectedStatus
                """)
                .param("newStatus", newStatus.name())
                .param("now", Timestamp.from(now))
                .param("id", id)
                .param("tenantId", tenantId)
                .param("expectedStatus", expectedStatus.name())
                .update();
    }

    public int updateTotalAndStatus(
            UUID tenantId,
            UUID id,
            BigDecimal newTotalAmountTry,
            ReservationStatus expectedStatus,
            ReservationStatus newStatus,
            Instant now) {
        return jdbc.sql("""
                UPDATE reservations
                   SET total_amount_try = :total,
                       status = :newStatus,
                       version = version + 1,
                       updated_at = :now
                 WHERE id = :id AND tenant_id = :tenantId AND status = :expectedStatus
                """)
                .param("total", newTotalAmountTry)
                .param("newStatus", newStatus.name())
                .param("now", Timestamp.from(now))
                .param("id", id)
                .param("tenantId", tenantId)
                .param("expectedStatus", expectedStatus.name())
                .update();
    }

    public int touchVersion(UUID tenantId, UUID id, Instant now) {
        return jdbc.sql("""
                UPDATE reservations
                   SET version = version + 1,
                       updated_at = :now
                 WHERE id = :id AND tenant_id = :tenantId
                """)
                .param("now", Timestamp.from(now))
                .param("id", id)
                .param("tenantId", tenantId)
                .update();
    }

    public int updateStayPeriodAndTotal(
            UUID tenantId,
            UUID id,
            LocalDate checkIn,
            LocalDate checkOut,
            BigDecimal totalAmountTry,
            ReservationStatus expectedStatus,
            ReservationStatus newStatus,
            Instant now) {
        return jdbc.sql("""
                UPDATE reservations
                   SET stay_period = daterange(:checkIn, :checkOut, '[)'),
                       total_amount_try = :total,
                       status = :newStatus,
                       version = version + 1,
                       updated_at = :now
                 WHERE id = :id
                   AND tenant_id = :tenantId
                   AND status = :expectedStatus
                """)
                .param("checkIn", Date.valueOf(checkIn))
                .param("checkOut", Date.valueOf(checkOut))
                .param("total", totalAmountTry)
                .param("newStatus", newStatus.name())
                .param("now", Timestamp.from(now))
                .param("id", id)
                .param("tenantId", tenantId)
                .param("expectedStatus", expectedStatus.name())
                .update();
    }

    public int updateHoldExpiresAt(
            UUID tenantId, UUID id, Instant newExpiresAt, Instant now) {
        return jdbc.sql("""
                UPDATE reservations
                   SET hold_expires_at = :newExpiresAt,
                       version = version + 1,
                       updated_at = :now
                 WHERE id = :id
                   AND tenant_id = :tenantId
                   AND status = 'HOLD'
                """)
                .param("newExpiresAt", Timestamp.from(newExpiresAt))
                .param("now", Timestamp.from(now))
                .param("id", id)
                .param("tenantId", tenantId)
                .update();
    }

    public int updateNotes(UUID tenantId, UUID id, String notes, Instant now) {
        return jdbc.sql("""
                UPDATE reservations
                   SET notes = :notes,
                       updated_at = :now
                 WHERE id = :id AND tenant_id = :tenantId
                """)
                .param("notes", notes)
                .param("now", Timestamp.from(now))
                .param("id", id)
                .param("tenantId", tenantId)
                .update();
    }

    public int updatePropertyId(
            UUID tenantId, UUID id, UUID expectedSourcePropertyId, UUID targetPropertyId, Instant now) {
        return jdbc.sql("""
                UPDATE reservations
                   SET property_id = :targetPropertyId,
                       version = version + 1,
                       updated_at = :now
                 WHERE id = :id
                   AND tenant_id = :tenantId
                   AND property_id = :expectedSourcePropertyId
                """)
                .param("targetPropertyId", targetPropertyId)
                .param("now", Timestamp.from(now))
                .param("id", id)
                .param("tenantId", tenantId)
                .param("expectedSourcePropertyId", expectedSourcePropertyId)
                .update();
    }

    public List<ReservationResponse> findActiveOverlappingForCalendar(
            UUID tenantId, LocalDate from, LocalDate to, UUID businessId) {
        StringBuilder sql = new StringBuilder("""
                SELECT r.id, r.tenant_id, r.property_id, r.public_token, r.guest_name, r.guest_phone, r.channel,
                       r.agency_commission_ratio, lower(r.stay_period) AS check_in, upper(r.stay_period) AS check_out,
                       r.status, r.total_amount_try, r.cancel_deposit_ratio,
                       COALESCE(pay.paid_amount_try, 0.00) AS paid_amount_try,
                       r.notes, r.hold_expires_at, r.created_at, r.updated_at
                  FROM reservations r
                  JOIN properties p ON p.id = r.property_id
                  LEFT JOIN (
                      SELECT pi.reservation_id,
                             SUM(CASE WHEN pi.kind IN ('REFUND', 'REVERSAL') THEN -pi.amount_try ELSE pi.amount_try END) AS paid_amount_try
                        FROM payment_intents pi
                       WHERE pi.tenant_id = :tenantId
                         AND pi.status = 'SUCCEEDED'
                       GROUP BY pi.reservation_id
                  ) pay ON pay.reservation_id = r.id
                 WHERE r.tenant_id = :tenantId
                   AND r.status IN ('HOLD', 'CONFIRMED', 'PAID_IN_FULL')
                   AND r.stay_period && daterange(:fromDate, :toDate, '[)')
                """);
        Map<String, Object> params = new HashMap<>();
        params.put("tenantId", tenantId);
        params.put("fromDate", Date.valueOf(from));
        params.put("toDate", Date.valueOf(to));
        if (businessId != null) {
            sql.append(" AND p.business_id = :businessId");
            params.put("businessId", businessId);
        }
        sql.append(" ORDER BY lower(r.stay_period) ASC, r.created_at ASC");

        var spec = jdbc.sql(sql.toString());
        for (Map.Entry<String, Object> entry : params.entrySet()) {
            spec = spec.param(entry.getKey(), entry.getValue());
        }
        return spec.query(this::mapRow).list();
    }

    public int countActiveHoldsForPropertyByPhone(
            UUID tenantId, UUID propertyId, String last10Digits, Instant now) {
        Integer cnt = jdbc.sql("""
                SELECT COUNT(*)
                  FROM reservations
                 WHERE tenant_id = :tenantId
                   AND property_id = :propertyId
                   AND status = 'HOLD'
                   AND hold_expires_at > :now
                   AND right(regexp_replace(guest_phone, '[^0-9]', '', 'g'), 10) = :last10
                """)
                .param("tenantId", tenantId)
                .param("propertyId", propertyId)
                .param("now", Timestamp.from(now))
                .param("last10", last10Digits)
                .query(Integer.class)
                .single();
        return cnt != null ? cnt : 0;
    }

    public int countActiveHoldsForTenantByPhone(UUID tenantId, String last10Digits, Instant now) {
        Integer cnt = jdbc.sql("""
                SELECT COUNT(*)
                  FROM reservations
                 WHERE tenant_id = :tenantId
                   AND status = 'HOLD'
                   AND hold_expires_at > :now
                   AND right(regexp_replace(guest_phone, '[^0-9]', '', 'g'), 10) = :last10
                """)
                .param("tenantId", tenantId)
                .param("now", Timestamp.from(now))
                .param("last10", last10Digits)
                .query(Integer.class)
                .single();
        return cnt != null ? cnt : 0;
    }

    public List<ExpiredHoldRow> expireOverdueHolds(Instant now, int limit) {
        return jdbc.sql("""
                WITH due AS (
                    SELECT r.id
                      FROM reservations r
                     WHERE r.status = 'HOLD'
                       AND r.hold_expires_at <= :now
                       AND NOT EXISTS (
                           SELECT 1
                             FROM payment_intents pi
                            WHERE pi.reservation_id = r.id
                              AND pi.kind <> 'REFUND'
                              AND pi.status IN ('PENDING', 'UNKNOWN')
                       )
                     ORDER BY r.hold_expires_at ASC
                     LIMIT :limit
                       FOR UPDATE OF r SKIP LOCKED
                )
                UPDATE reservations r
                   SET status = 'EXPIRED',
                       version = r.version + 1,
                       updated_at = :now
                  FROM due
                 WHERE r.id = due.id
                   AND r.status = 'HOLD'
                   AND NOT EXISTS (
                       SELECT 1
                         FROM payment_intents pi
                        WHERE pi.reservation_id = r.id
                          AND pi.kind <> 'REFUND'
                          AND pi.status IN ('PENDING', 'UNKNOWN')
                   )
                RETURNING r.id, r.tenant_id, r.property_id
                """)
                .param("now", Timestamp.from(now))
                .param("limit", limit)
                .query((rs, rowNum) -> new ExpiredHoldRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("tenant_id", UUID.class),
                        rs.getObject("property_id", UUID.class)))
                .list();
    }

    public List<PaymentIntentSummary> findPaymentSummaries(UUID tenantId, UUID reservationId) {
        return jdbc.sql("""
                SELECT id, kind, amount_try, method, provider_tx_id, status, settled_at, failure_reason, reversed_intent_id
                  FROM payment_intents
                 WHERE tenant_id = :tenantId AND reservation_id = :reservationId
                 ORDER BY created_at ASC
                """)
                .param("tenantId", tenantId)
                .param("reservationId", reservationId)
                .query((rs, rowNum) -> {
                    Timestamp settled = rs.getTimestamp("settled_at");
                    return new PaymentIntentSummary(
                            rs.getObject("id", UUID.class),
                            rs.getString("kind"),
                            rs.getBigDecimal("amount_try"),
                            rs.getString("method"),
                            rs.getString("provider_tx_id"),
                            rs.getString("status"),
                            settled != null ? settled.toInstant() : null,
                            rs.getString("failure_reason"),
                            rs.getObject("reversed_intent_id", UUID.class));
                })
                .list();
    }

    private String baseSelect() {
        return """
                SELECT r.id, r.tenant_id, r.property_id, r.public_token, r.guest_name, r.guest_phone, r.channel,
                       r.agency_commission_ratio, lower(r.stay_period) AS check_in, upper(r.stay_period) AS check_out,
                       r.status, r.total_amount_try, r.cancel_deposit_ratio,
                       COALESCE((
                           SELECT SUM(CASE WHEN pi.kind IN ('REFUND', 'REVERSAL') THEN -pi.amount_try ELSE pi.amount_try END)
                             FROM payment_intents pi
                            WHERE pi.reservation_id = r.id
                              AND pi.status = 'SUCCEEDED'
                       ), 0.00) AS paid_amount_try,
                       r.notes, r.hold_expires_at, r.created_at, r.updated_at
                  FROM reservations r
                """;
    }

    private ReservationResponse mapRow(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        Timestamp holdExp = rs.getTimestamp("hold_expires_at");
        ReservationStatus status = ReservationStatus.valueOf(rs.getString("status"));
        BigDecimal total = rs.getBigDecimal("total_amount_try").setScale(2, RoundingMode.HALF_UP);
        BigDecimal paid = rs.getBigDecimal("paid_amount_try").setScale(2, RoundingMode.HALF_UP);
        BigDecimal remaining = (status == ReservationStatus.CANCELLED || status == ReservationStatus.EXPIRED)
                ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                : total.subtract(paid).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
        return new ReservationResponse(
                rs.getObject("id", UUID.class),
                rs.getObject("property_id", UUID.class),
                rs.getString("public_token"),
                rs.getString("guest_name"),
                rs.getString("guest_phone"),
                BookingChannel.valueOf(rs.getString("channel")),
                rs.getBigDecimal("agency_commission_ratio"),
                rs.getDate("check_in").toLocalDate(),
                rs.getDate("check_out").toLocalDate(),
                status,
                total,
                paid,
                remaining,
                rs.getBigDecimal("cancel_deposit_ratio").setScale(2, RoundingMode.HALF_UP),
                rs.getString("notes"),
                holdExp != null ? holdExp.toInstant() : null,
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }
}
