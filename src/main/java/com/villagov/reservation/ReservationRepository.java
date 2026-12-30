package com.villagov.reservation;

import com.villagov.reservation.ReservationDtos.PaymentIntentSummary;
import com.villagov.reservation.ReservationDtos.ReservationResponse;
import java.math.BigDecimal;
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
            BigDecimal depositAmountTry,
            String notes,
            Instant holdExpiresAt,
            Instant now) {
        jdbc.sql("""
                INSERT INTO reservations (
                    id, tenant_id, property_id, public_token, guest_name, guest_phone, channel,
                    agency_commission_ratio, stay_period, status, total_amount_try, deposit_amount_try,
                    notes, hold_expires_at, version, created_at, updated_at
                ) VALUES (
                    :id, :tenantId, :propertyId, :publicToken, :guestName, :guestPhone, :channel,
                    :commissionRatio, daterange(:checkIn, :checkOut, '[)'), 'HOLD', :total, :deposit,
                    :notes, :holdExpiresAt, 0, :now, :now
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
                .param("deposit", depositAmountTry)
                .param("notes", notes)
                .param("holdExpiresAt", Timestamp.from(holdExpiresAt))
                .param("now", Timestamp.from(now))
                .update();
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
                depositAmountTry,
                notes,
                holdExpiresAt,
                now,
                now);
    }

    public Optional<ReservationResponse> findById(UUID tenantId, UUID id) {
        return jdbc.sql(baseSelect() + " WHERE id = :id AND tenant_id = :tenantId")
                .param("id", id)
                .param("tenantId", tenantId)
                .query(this::mapRow)
                .optional();
    }

    public Optional<ReservationResponse> findByIdForUpdate(UUID tenantId, UUID id) {
        return jdbc.sql(baseSelect() + " WHERE id = :id AND tenant_id = :tenantId FOR UPDATE")
                .param("id", id)
                .param("tenantId", tenantId)
                .query(this::mapRow)
                .optional();
    }

    public Optional<ReservationWithTenant> findByPublicToken(String publicToken) {
        return jdbc.sql(baseSelect() + " WHERE public_token = :token")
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
        StringBuilder sql = new StringBuilder(baseSelect()).append(" WHERE tenant_id = :tenantId");
        Map<String, Object> params = new HashMap<>();
        params.put("tenantId", tenantId);

        if (propertyId != null) {
            sql.append(" AND property_id = :propertyId");
            params.put("propertyId", propertyId);
        }
        if (status != null) {
            sql.append(" AND status = :status");
            params.put("status", status.name());
        }
        if (from != null && to != null && to.isAfter(from)) {
            sql.append(" AND stay_period && daterange(:fromDate, :toDate, '[)')");
            params.put("fromDate", Date.valueOf(from));
            params.put("toDate", Date.valueOf(to));
        } else {
            if (from != null) {
                sql.append(" AND upper(stay_period) > :fromDate");
                params.put("fromDate", Date.valueOf(from));
            }
            if (to != null) {
                sql.append(" AND lower(stay_period) < :toDate");
                params.put("toDate", Date.valueOf(to));
            }
        }
        if (queryText != null && !queryText.isBlank()) {
            sql.append(" AND (LOWER(guest_name) LIKE :q OR LOWER(guest_phone) LIKE :q)");
            params.put("q", "%" + queryText.trim().toLowerCase() + "%");
        }
        sql.append(" ORDER BY created_at DESC LIMIT :limit");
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
                              AND pi.kind = 'DEPOSIT'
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
                SELECT id, kind, amount_try, method, provider_tx_id, status, settled_at, failure_reason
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
                            rs.getString("failure_reason"));
                })
                .list();
    }

    private String baseSelect() {
        return """
                SELECT id, tenant_id, property_id, public_token, guest_name, guest_phone, channel,
                       agency_commission_ratio, lower(stay_period) AS check_in, upper(stay_period) AS check_out,
                       status, total_amount_try, deposit_amount_try, notes, hold_expires_at, created_at, updated_at
                  FROM reservations
                """;
    }

    private ReservationResponse mapRow(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        Timestamp holdExp = rs.getTimestamp("hold_expires_at");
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
                ReservationStatus.valueOf(rs.getString("status")),
                rs.getBigDecimal("total_amount_try"),
                rs.getBigDecimal("deposit_amount_try"),
                rs.getString("notes"),
                holdExp != null ? holdExp.toInstant() : null,
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }
}
