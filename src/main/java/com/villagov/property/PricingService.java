package com.villagov.property;

import com.villagov.auth.TenantContext;
import com.villagov.common.ApiException;
import com.villagov.common.GlobalExceptionHandler;
import com.villagov.property.PropertyDtos.CreatePriceOverrideRequest;
import com.villagov.property.PropertyDtos.PriceOverrideResponse;
import com.villagov.property.PropertyDtos.PriceQuoteResponse;
import com.villagov.property.PropertyDtos.PropertyResponse;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Computes night-by-night stay quotes using priority:
 * 1) Custom date-range override (holidays / peak season)
 * 2) Friday & Saturday weekend_rate_try (if configured)
 * 3) Property base nightly_rate_try
 */
@Service
public class PricingService {

    private final JdbcClient jdbc;
    private final PropertyRepository propertyRepository;
    private final Clock clock;

    public PricingService(JdbcClient jdbc, PropertyRepository propertyRepository, Clock clock) {
        this.jdbc = jdbc;
        this.propertyRepository = propertyRepository;
        this.clock = clock;
    }

    public List<PriceOverrideResponse> listOverrides(UUID propertyId) {
        UUID tenantId = TenantContext.requireTenantId();
        requireProperty(tenantId, propertyId);
        return listOverridesRaw(tenantId, propertyId);
    }

    public List<PriceOverrideResponse> listOverridesRaw(UUID tenantId, UUID propertyId) {
        return jdbc.sql("""
                SELECT id, property_id, lower(price_period) AS start_date,
                       upper(price_period) AS end_date, nightly_rate_try, label, created_at
                  FROM property_price_overrides
                 WHERE tenant_id = :tid AND property_id = :pid
                 ORDER BY lower(price_period) ASC
                """)
                .param("tid", tenantId)
                .param("pid", propertyId)
                .query(this::mapOverride)
                .list();
    }

    public List<PriceOverrideResponse> findOverlappingOverrides(
            UUID tenantId, UUID propertyId, LocalDate from, LocalDate to) {
        return jdbc.sql("""
                SELECT id, property_id, lower(price_period) AS start_date,
                       upper(price_period) AS end_date, nightly_rate_try, label, created_at
                  FROM property_price_overrides
                 WHERE tenant_id = :tid
                   AND property_id = :pid
                   AND price_period && daterange(:fromDate, :toDate, '[)')
                 ORDER BY lower(price_period) ASC
                """)
                .param("tid", tenantId)
                .param("pid", propertyId)
                .param("fromDate", Date.valueOf(from))
                .param("toDate", Date.valueOf(to))
                .query(this::mapOverride)
                .list();
    }

    @Transactional
    public PriceOverrideResponse createOverride(UUID propertyId, CreatePriceOverrideRequest req) {
        UUID tenantId = TenantContext.requireTenantId();
        requireProperty(tenantId, propertyId);
        long nights = ChronoUnit.DAYS.between(req.startDate(), req.endDate());
        if (nights < 1 || nights > 365) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_DATE_RANGE",
                    "Price override period must span between 1 and 365 nights.");
        }
        String label = (req.label() == null || req.label().isBlank()) ? "Ozel Fiyat" : req.label().trim();
        BigDecimal rate = req.nightlyRateTry().setScale(2, RoundingMode.HALF_UP);
        UUID id = UUID.randomUUID();
        var now = clock.instant();
        try {
            jdbc.sql("""
                    INSERT INTO property_price_overrides (
                        id, tenant_id, property_id, price_period, nightly_rate_try, label, created_at
                    ) VALUES (
                        :id, :tid, :pid, daterange(:startDate, :endDate, '[)'), :rate, :label, :now
                    )
                    """)
                    .param("id", id)
                    .param("tid", tenantId)
                    .param("pid", propertyId)
                    .param("startDate", Date.valueOf(req.startDate()))
                    .param("endDate", Date.valueOf(req.endDate()))
                    .param("rate", rate)
                    .param("label", label)
                    .param("now", Timestamp.from(now))
                    .update();
        } catch (DataAccessException ex) {
            if ("23P01".equals(GlobalExceptionHandler.extractSqlState(ex))) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "PRICE_OVERRIDE_OVERLAP",
                        "Another price override already covers part of this date range.");
            }
            throw ex;
        }
        return new PriceOverrideResponse(id, propertyId, req.startDate(), req.endDate(), rate, label, now);
    }

    @Transactional
    public void deleteOverride(UUID propertyId, UUID overrideId) {
        UUID tenantId = TenantContext.requireTenantId();
        int deleted = jdbc.sql("""
                DELETE FROM property_price_overrides
                 WHERE id = :oid AND property_id = :pid AND tenant_id = :tid
                """)
                .param("oid", overrideId)
                .param("pid", propertyId)
                .param("tid", tenantId)
                .update();
        if (deleted == 0) {
            throw new ApiException(
                    HttpStatus.NOT_FOUND, "PRICE_OVERRIDE_NOT_FOUND", "Price override not found.");
        }
    }

    public PriceQuoteResponse quote(UUID propertyId, LocalDate checkIn, LocalDate checkOut) {
        UUID tenantId = TenantContext.requireTenantId();
        PropertyResponse prop = requireProperty(tenantId, propertyId);
        return calculateQuote(tenantId, prop, checkIn, checkOut);
    }

    public PriceQuoteResponse calculateQuote(
            UUID tenantId, PropertyResponse prop, LocalDate checkIn, LocalDate checkOut) {
        long nights = ChronoUnit.DAYS.between(checkIn, checkOut);
        if (nights < 1 || nights > 60) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_STAY_PERIOD",
                    "Stay must be between 1 and 60 nights (checkOut > checkIn).");
        }
        List<PriceOverrideResponse> overrides = findOverlappingOverrides(tenantId, prop.id(), checkIn, checkOut);
        BigDecimal total = BigDecimal.ZERO;
        boolean usedDynamic = false;

        for (LocalDate day = checkIn; day.isBefore(checkOut); day = day.plusDays(1)) {
            final LocalDate currentDay = day;
            BigDecimal overrideRate = overrides.stream()
                    .filter(o -> !currentDay.isBefore(o.startDate()) && currentDay.isBefore(o.endDate()))
                    .map(PriceOverrideResponse::nightlyRateTry)
                    .findFirst()
                    .orElse(null);

            if (overrideRate != null) {
                total = total.add(overrideRate);
                usedDynamic = true;
            } else if (prop.weekendRateTry() != null
                    && (day.getDayOfWeek() == DayOfWeek.FRIDAY || day.getDayOfWeek() == DayOfWeek.SATURDAY)) {
                total = total.add(prop.weekendRateTry());
                usedDynamic = true;
            } else {
                total = total.add(prop.nightlyRateTry());
            }
        }
        return new PriceQuoteResponse(
                prop.id(), checkIn, checkOut, nights, total.setScale(2, RoundingMode.HALF_UP), usedDynamic);
    }

    private PropertyResponse requireProperty(UUID tenantId, UUID propertyId) {
        return propertyRepository.findById(tenantId, propertyId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "PROPERTY_NOT_FOUND", "Property not found: " + propertyId));
    }

    private PriceOverrideResponse mapOverride(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new PriceOverrideResponse(
                rs.getObject("id", UUID.class),
                rs.getObject("property_id", UUID.class),
                rs.getDate("start_date").toLocalDate(),
                rs.getDate("end_date").toLocalDate(),
                rs.getBigDecimal("nightly_rate_try").setScale(2, RoundingMode.HALF_UP),
                rs.getString("label"),
                rs.getTimestamp("created_at").toInstant());
    }
}
