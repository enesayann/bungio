package com.villagov.dashboard;

import com.villagov.auth.TenantContext;
import com.villagov.reservation.ReservationDtos.ReservationResponse;
import com.villagov.reservation.ReservationRepository;
import com.villagov.reservation.ReservationStatus;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/dashboard")
public class DashboardController {

    public record TodayDashboardResponse(
            LocalDate businessDate,
            int todayCheckInCount,
            int todayCheckOutCount,
            int activeHoldCount,
            int unknownBankPaymentsCount,
            BigDecimal monthNetCollectedTry,
            BigDecimal monthBankCollectedTry,
            BigDecimal monthCashCollectedTry,
            List<ReservationResponse> todayCheckIns,
            List<ReservationResponse> todayCheckOuts,
            List<ReservationResponse> activeHolds) {}

    private final JdbcClient jdbc;
    private final ReservationRepository reservationRepository;
    private final Clock clock;
    private final ZoneId businessZoneId;

    public DashboardController(
            JdbcClient jdbc,
            ReservationRepository reservationRepository,
            Clock clock,
            ZoneId businessZoneId) {
        this.jdbc = jdbc;
        this.reservationRepository = reservationRepository;
        this.clock = clock;
        this.businessZoneId = businessZoneId;
    }

    @GetMapping("/today")
    public TodayDashboardResponse today() {
        UUID tenantId = TenantContext.requireTenantId();
        Instant now = clock.instant();
        LocalDate today = LocalDate.ofInstant(now, businessZoneId);

        List<ReservationResponse> overlappingToday =
                reservationRepository.search(tenantId, null, null, today.minusDays(1), today.plusDays(1), null, 300);

        List<ReservationResponse> checkIns = overlappingToday.stream()
                .filter(r -> (r.status() == ReservationStatus.CONFIRMED || r.status() == ReservationStatus.PAID_IN_FULL)
                        && r.checkIn().equals(today))
                .toList();

        List<ReservationResponse> checkOuts = overlappingToday.stream()
                .filter(r -> (r.status() == ReservationStatus.CONFIRMED || r.status() == ReservationStatus.PAID_IN_FULL)
                        && r.checkOut().equals(today))
                .toList();

        List<ReservationResponse> activeHolds =
                reservationRepository.search(tenantId, null, ReservationStatus.HOLD, null, null, null, 100).stream()
                        .filter(r -> r.holdExpiresAt() == null || r.holdExpiresAt().isAfter(now))
                        .sorted(Comparator.comparing(
                                ReservationResponse::holdExpiresAt,
                                Comparator.nullsLast(Comparator.naturalOrder())))
                        .toList();

        Integer unknownCnt = jdbc.sql("""
                SELECT COUNT(*) FROM payment_intents
                 WHERE tenant_id = :tid AND status = 'UNKNOWN'
                """)
                .param("tid", tenantId)
                .query(Integer.class)
                .single();

        YearMonth ym = YearMonth.from(today);
        Instant monthStartUtc = ym.atDay(1).atStartOfDay(businessZoneId).toInstant();
        Instant monthEndUtc = ym.plusMonths(1).atDay(1).atStartOfDay(businessZoneId).toInstant();

        record MonthSums(BigDecimal bank, BigDecimal cash) {}
        MonthSums sums = jdbc.sql("""
                SELECT COALESCE(SUM(CASE
                           WHEN method IN ('IBAN', 'POS') THEN (CASE WHEN kind IN ('REFUND', 'REVERSAL') THEN -amount_try ELSE amount_try END)
                           ELSE 0.00 END), 0.00) AS bank_net,
                       COALESCE(SUM(CASE
                           WHEN method = 'CASH' THEN (CASE WHEN kind IN ('REFUND', 'REVERSAL') THEN -amount_try ELSE amount_try END)
                           ELSE 0.00 END), 0.00) AS cash_net
                  FROM payment_intents
                 WHERE tenant_id = :tid
                   AND status = 'SUCCEEDED'
                   AND settled_at >= :startUtc
                   AND settled_at < :endUtc
                """)
                .param("tid", tenantId)
                .param("startUtc", Timestamp.from(monthStartUtc))
                .param("endUtc", Timestamp.from(monthEndUtc))
                .query((rs, rowNum) -> new MonthSums(
                        rs.getBigDecimal("bank_net").setScale(2, RoundingMode.HALF_UP),
                        rs.getBigDecimal("cash_net").setScale(2, RoundingMode.HALF_UP)))
                .single();

        BigDecimal totalNet = sums.bank().add(sums.cash()).setScale(2, RoundingMode.HALF_UP);

        return new TodayDashboardResponse(
                today,
                checkIns.size(),
                checkOuts.size(),
                activeHolds.size(),
                unknownCnt != null ? unknownCnt : 0,
                totalNet,
                sums.bank(),
                sums.cash(),
                checkIns,
                checkOuts,
                activeHolds);
    }
}
