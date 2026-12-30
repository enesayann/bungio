package com.villagov.property;

import com.villagov.property.PropertyDtos.BookedRange;
import com.villagov.property.PropertyDtos.PropertyResponse;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class PropertyRepository {

    private final JdbcClient jdbc;

    public PropertyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public PropertyResponse insert(
            UUID id,
            String code,
            String name,
            String district,
            int maxGuests,
            BigDecimal nightlyRateTry,
            BigDecimal depositRatio,
            Instant now) {
        jdbc.sql("""
                INSERT INTO properties (
                    id, code, name, district, max_guests, nightly_rate_try, deposit_ratio, active, created_at
                ) VALUES (
                    :id, :code, :name, :district, :maxGuests, :rate, :ratio, TRUE, :now
                )
                """)
                .param("id", id)
                .param("code", code)
                .param("name", name)
                .param("district", district)
                .param("maxGuests", maxGuests)
                .param("rate", nightlyRateTry)
                .param("ratio", depositRatio)
                .param("now", Timestamp.from(now))
                .update();
        return new PropertyResponse(id, code, name, district, maxGuests, nightlyRateTry, depositRatio, true, now);
    }

    public Optional<PropertyResponse> findById(UUID id) {
        return jdbc.sql("""
                SELECT id, code, name, district, max_guests, nightly_rate_try, deposit_ratio, active, created_at
                  FROM properties
                 WHERE id = :id
                """)
                .param("id", id)
                .query(this::mapProperty)
                .optional();
    }

    public List<PropertyResponse> findAll(boolean activeOnly) {
        String sql = """
                SELECT id, code, name, district, max_guests, nightly_rate_try, deposit_ratio, active, created_at
                  FROM properties
                """
                + (activeOnly ? " WHERE active = TRUE" : "")
                + " ORDER BY created_at DESC";
        return jdbc.sql(sql).query(this::mapProperty).list();
    }

    public PropertyResponse update(
            UUID id,
            String name,
            String district,
            int maxGuests,
            BigDecimal nightlyRateTry,
            BigDecimal depositRatio,
            boolean active) {
        jdbc.sql("""
                UPDATE properties
                   SET name = :name,
                       district = :district,
                       max_guests = :maxGuests,
                       nightly_rate_try = :rate,
                       deposit_ratio = :ratio,
                       active = :active
                 WHERE id = :id
                """)
                .param("name", name)
                .param("district", district)
                .param("maxGuests", maxGuests)
                .param("rate", nightlyRateTry)
                .param("ratio", depositRatio)
                .param("active", active)
                .param("id", id)
                .update();
        return findById(id).orElseThrow();
    }

    public List<BookedRange> findActiveRanges(UUID propertyId, LocalDate from, LocalDate to) {
        return jdbc.sql("""
                SELECT lower(stay_period) AS check_in,
                       upper(stay_period) AS check_out,
                       status
                  FROM reservations
                 WHERE property_id = :propertyId
                   AND status IN ('HOLD', 'CONFIRMED', 'PAID_IN_FULL')
                   AND stay_period && daterange(:fromDate, :toDate, '[)')
                 ORDER BY lower(stay_period)
                """)
                .param("propertyId", propertyId)
                .param("fromDate", Date.valueOf(from))
                .param("toDate", Date.valueOf(to))
                .query((rs, rowNum) -> new BookedRange(
                        rs.getDate("check_in").toLocalDate(),
                        rs.getDate("check_out").toLocalDate(),
                        rs.getString("status")))
                .list();
    }

    private PropertyResponse mapProperty(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new PropertyResponse(
                rs.getObject("id", UUID.class),
                rs.getString("code"),
                rs.getString("name"),
                rs.getString("district"),
                rs.getInt("max_guests"),
                rs.getBigDecimal("nightly_rate_try"),
                rs.getBigDecimal("deposit_ratio"),
                rs.getBoolean("active"),
                rs.getTimestamp("created_at").toInstant());
    }
}
