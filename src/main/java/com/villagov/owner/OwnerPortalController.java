package com.villagov.owner;

import com.villagov.auth.AuthPrincipal;
import com.villagov.auth.TenantContext;
import com.villagov.common.ApiException;
import com.villagov.property.PropertyDtos.AvailabilityResponse;
import com.villagov.property.PropertyDtos.PropertyResponse;
import com.villagov.property.PropertyRepository;
import com.villagov.property.PropertyService;
import com.villagov.reservation.BookingChannel;
import com.villagov.reservation.ReservationStatus;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Service
class OwnerPortalService {

    public record OwnerPropertyOption(
            UUID id, String code, String name, String district, BigDecimal nightlyRateTry) {}

    public record OwnerReservationItem(
            UUID reservationId,
            String guestDisplayName,
            String maskedGuestPhone,
            BookingChannel channel,
            ReservationStatus status,
            LocalDate checkIn,
            LocalDate checkOut,
            long nightsInSelectedMonth,
            BigDecimal proratedGrossAmountTry,
            BigDecimal proratedNetAmountTry) {}

    public record OwnerOverviewResponse(
            String month,
            int daysInMonth,
            List<OwnerPropertyOption> assignedProperties,
            OwnerPropertyOption selectedProperty,
            long occupiedNights,
            BigDecimal occupancyRatePercent,
            BigDecimal confirmedGrossRevenueTry,
            BigDecimal confirmedNetRevenueTry,
            BigDecimal collectedInMonthTry,
            List<LocalDate> availableDates,
            List<OwnerReservationItem> reservations) {}

    private record RawStay(
            UUID id,
            String guestName,
            String guestPhone,
            BookingChannel channel,
            BigDecimal commissionRatio,
            LocalDate checkIn,
            LocalDate checkOut,
            ReservationStatus status,
            BigDecimal totalAmountTry) {}

    private final JdbcClient jdbc;
    private final PropertyRepository propertyRepository;
    private final PropertyService propertyService;
    private final Clock clock;
    private final ZoneId businessZoneId;

    OwnerPortalService(
            JdbcClient jdbc,
            PropertyRepository propertyRepository,
            PropertyService propertyService,
            Clock clock,
            ZoneId businessZoneId) {
        this.jdbc = jdbc;
        this.propertyRepository = propertyRepository;
        this.propertyService = propertyService;
        this.clock = clock;
        this.businessZoneId = businessZoneId;
    }

    public OwnerOverviewResponse getOverview(String monthParam, UUID requestedPropertyId) {
        AuthPrincipal principal = TenantContext.requirePrincipal();
        YearMonth ym = parseYearMonth(monthParam);
        LocalDate monthStart = ym.atDay(1);
        LocalDate monthEndExclusive = ym.plusMonths(1).atDay(1);
        int daysInMonth = ym.lengthOfMonth();

        List<PropertyResponse> assigned =
                propertyRepository.findAssignedToOwner(principal.tenantId(), principal.userId());
        List<OwnerPropertyOption> options = assigned.stream()
                .map(p -> new OwnerPropertyOption(p.id(), p.code(), p.name(), p.district(), p.nightlyRateTry()))
                .toList();

        if (options.isEmpty()) {
            if (requestedPropertyId != null) {
                throw new ApiException(
                        HttpStatus.FORBIDDEN,
                        "PROPERTY_ACCESS_DENIED",
                        "Owner does not have access to property: " + requestedPropertyId);
            }
            return new OwnerOverviewResponse(
                    ym.toString(),
                    daysInMonth,
                    List.of(),
                    null,
                    0,
                    BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
                    BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
                    BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
                    BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
                    List.of(),
                    List.of());
        }

        OwnerPropertyOption selected;
        if (requestedPropertyId != null) {
            selected = options.stream()
                    .filter(o -> o.id().equals(requestedPropertyId))
                    .findFirst()
                    .orElseThrow(() -> new ApiException(
                            HttpStatus.FORBIDDEN,
                            "PROPERTY_ACCESS_DENIED",
                            "Owner does not have access to property: " + requestedPropertyId));
        } else {
            selected = options.get(0);
        }

        List<RawStay> stays = jdbc.sql("""
                SELECT id, guest_name, guest_phone, channel, agency_commission_ratio,
                       lower(stay_period) AS check_in, upper(stay_period) AS check_out,
                       status, total_amount_try
                  FROM reservations
                 WHERE tenant_id = :tid
                   AND property_id = :pid
                   AND status IN ('CONFIRMED', 'PAID_IN_FULL', 'HOLD')
                   AND stay_period && daterange(:mStart, :mEnd, '[)')
                 ORDER BY lower(stay_period) ASC
                """)
                .param("tid", principal.tenantId())
                .param("pid", selected.id())
                .param("mStart", Date.valueOf(monthStart))
                .param("mEnd", Date.valueOf(monthEndExclusive))
                .query((rs, rowNum) -> new RawStay(
                        rs.getObject("id", UUID.class),
                        rs.getString("guest_name"),
                        rs.getString("guest_phone"),
                        BookingChannel.valueOf(rs.getString("channel")),
                        rs.getBigDecimal("agency_commission_ratio"),
                        rs.getDate("check_in").toLocalDate(),
                        rs.getDate("check_out").toLocalDate(),
                        ReservationStatus.valueOf(rs.getString("status")),
                        rs.getBigDecimal("total_amount_try")))
                .list();

        long occupiedNights = 0;
        BigDecimal grossRevenue = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        BigDecimal netRevenue = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        List<OwnerReservationItem> items = new ArrayList<>(stays.size());

        for (RawStay s : stays) {
            LocalDate effStart = s.checkIn().isAfter(monthStart) ? s.checkIn() : monthStart;
            LocalDate effEnd = s.checkOut().isBefore(monthEndExclusive) ? s.checkOut() : monthEndExclusive;
            long nightsInMonth = Math.max(0L, ChronoUnit.DAYS.between(effStart, effEnd));
            long totalStayNights = Math.max(1L, ChronoUnit.DAYS.between(s.checkIn(), s.checkOut()));

            BigDecimal proratedGross = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
            BigDecimal proratedNet = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

            // Only CONFIRMED and PAID_IN_FULL count toward occupancy and confirmed revenue (HOLD excluded)
            if (s.status() == ReservationStatus.CONFIRMED || s.status() == ReservationStatus.PAID_IN_FULL) {
                occupiedNights += nightsInMonth;
                proratedGross = s.totalAmountTry()
                        .multiply(BigDecimal.valueOf(nightsInMonth))
                        .divide(BigDecimal.valueOf(totalStayNights), 2, RoundingMode.HALF_UP);
                BigDecimal netMultiplier = BigDecimal.ONE.subtract(s.commissionRatio());
                proratedNet = proratedGross.multiply(netMultiplier).setScale(2, RoundingMode.HALF_UP);
                grossRevenue = grossRevenue.add(proratedGross);
                netRevenue = netRevenue.add(proratedNet);
            }

            items.add(new OwnerReservationItem(
                    s.id(),
                    s.guestName(),
                    maskPhone(s.guestPhone()),
                    s.channel(),
                    s.status(),
                    s.checkIn(),
                    s.checkOut(),
                    nightsInMonth,
                    proratedGross,
                    proratedNet));
        }

        BigDecimal occupancyPct = BigDecimal.valueOf(occupiedNights * 100L)
                .divide(BigDecimal.valueOf(daysInMonth), 2, RoundingMode.HALF_UP);

        Instant startUtc = monthStart.atStartOfDay(businessZoneId).toInstant();
        Instant endUtc = monthEndExclusive.atStartOfDay(businessZoneId).toInstant();
        BigDecimal collected = jdbc.sql("""
                SELECT COALESCE(SUM(
                    CASE WHEN pi.kind IN ('REFUND', 'REVERSAL') THEN -pi.amount_try ELSE pi.amount_try END
                ), 0.00)
                  FROM payment_intents pi
                  JOIN reservations r ON r.id = pi.reservation_id
                 WHERE pi.tenant_id = :tid
                   AND r.property_id = :pid
                   AND pi.status = 'SUCCEEDED'
                   AND pi.settled_at >= :startUtc
                   AND pi.settled_at < :endUtc
                """)
                .param("tid", principal.tenantId())
                .param("pid", selected.id())
                .param("startUtc", Timestamp.from(startUtc))
                .param("endUtc", Timestamp.from(endUtc))
                .query(BigDecimal.class)
                .single()
                .setScale(2, RoundingMode.HALF_UP);

        AvailabilityResponse availability =
                propertyService.computeAvailabilityUnchecked(selected.id(), monthStart, monthEndExclusive);

        return new OwnerOverviewResponse(
                ym.toString(),
                daysInMonth,
                options,
                selected,
                occupiedNights,
                occupancyPct,
                grossRevenue,
                netRevenue,
                collected,
                availability.availableDates(),
                items);
    }

    private YearMonth parseYearMonth(String monthParam) {
        if (monthParam == null || monthParam.isBlank()) {
            return YearMonth.from(LocalDate.ofInstant(clock.instant(), businessZoneId));
        }
        try {
            return YearMonth.parse(monthParam.trim());
        } catch (DateTimeParseException ex) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_MONTH_FORMAT",
                    "Expected month parameter in YYYY-MM format.");
        }
    }

    static String maskPhone(String phone) {
        if (phone == null || phone.length() < 6) {
            return "***";
        }
        String trimmed = phone.trim();
        int keepPrefix = Math.min(5, trimmed.length() - 2);
        int keepSuffix = 2;
        return trimmed.substring(0, keepPrefix)
                + "*****"
                + trimmed.substring(trimmed.length() - keepSuffix);
    }
}

@RestController
@RequestMapping("/api/v1/owner")
public class OwnerPortalController {

    private final OwnerPortalService ownerPortalService;

    public OwnerPortalController(OwnerPortalService ownerPortalService) {
        this.ownerPortalService = ownerPortalService;
    }

    @GetMapping("/overview")
    public OwnerPortalService.OwnerOverviewResponse overview(
            @RequestParam(required = false) String month,
            @RequestParam(required = false) UUID propertyId) {
        return ownerPortalService.getOverview(month, propertyId);
    }
}
