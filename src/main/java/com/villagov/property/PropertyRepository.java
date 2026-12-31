package com.villagov.property;

import com.villagov.property.PropertyDtos.AvailablePropertyOption;
import com.villagov.property.PropertyDtos.BookedRange;
import com.villagov.property.PropertyDtos.PropertyResponse;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class PropertyRepository {

    public record PropertyWithTenant(UUID tenantId, PropertyResponse property) {}

    private final JdbcClient jdbc;

    public PropertyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public PropertyResponse insert(
            UUID id,
            UUID tenantId,
            UUID businessId,
            String code,
            String slug,
            String name,
            String district,
            int maxGuests,
            BigDecimal nightlyRateTry,
            BigDecimal weekendRateTry,
            BigDecimal depositRatio,
            String description,
            String coverImageUrl,
            String icalToken,
            Instant now) {
        jdbc.sql("""
                INSERT INTO properties (
                    id, tenant_id, business_id, code, slug, name, district, max_guests,
                    nightly_rate_try, weekend_rate_try, deposit_ratio, active, description,
                    cover_image_url, ical_token, created_at
                ) VALUES (
                    :id, :tenantId, :businessId, :code, :slug, :name, :district, :maxGuests,
                    :rate, :weekendRate, :ratio, TRUE, :description, :coverUrl, :icalToken, :now
                )
                """)
                .param("id", id)
                .param("tenantId", tenantId)
                .param("businessId", businessId)
                .param("code", code)
                .param("slug", slug)
                .param("name", name)
                .param("district", district)
                .param("maxGuests", maxGuests)
                .param("rate", nightlyRateTry)
                .param("weekendRate", weekendRateTry)
                .param("ratio", depositRatio)
                .param("description", description)
                .param("coverUrl", coverImageUrl)
                .param("icalToken", icalToken)
                .param("now", Timestamp.from(now))
                .update();
        return findById(tenantId, id).orElseThrow();
    }

    public Optional<PropertyWithTenant> findByIcalToken(String icalToken) {
        return jdbc.sql(baseSelect() + " WHERE p.ical_token = :token")
                .param("token", icalToken)
                .query((rs, rowNum) -> new PropertyWithTenant(
                        rs.getObject("tenant_id", UUID.class), mapProperty(rs, rowNum)))
                .optional();
    }

    public Optional<PropertyResponse> findById(UUID tenantId, UUID id) {
        return jdbc.sql(baseSelect() + " WHERE p.id = :id AND p.tenant_id = :tenantId")
                .param("id", id)
                .param("tenantId", tenantId)
                .query(this::mapProperty)
                .optional();
    }

    public Optional<PropertyWithTenant> findActiveBySlug(String slug) {
        return jdbc.sql(baseSelect() + " WHERE p.slug = :slug AND p.active = TRUE")
                .param("slug", slug)
                .query((rs, rowNum) -> new PropertyWithTenant(
                        rs.getObject("tenant_id", UUID.class), mapProperty(rs, rowNum)))
                .optional();
    }

    public List<PropertyResponse> findAll(UUID tenantId, boolean activeOnly, UUID businessId) {
        StringBuilder sql = new StringBuilder(baseSelect()).append(" WHERE p.tenant_id = :tenantId");
        Map<String, Object> params = new HashMap<>();
        params.put("tenantId", tenantId);
        if (activeOnly) {
            sql.append(" AND p.active = TRUE");
        }
        if (businessId != null) {
            sql.append(" AND p.business_id = :businessId");
            params.put("businessId", businessId);
        }
        sql.append(" ORDER BY b.name ASC, p.name ASC, p.created_at DESC");

        var spec = jdbc.sql(sql.toString());
        for (Map.Entry<String, Object> e : params.entrySet()) {
            spec = spec.param(e.getKey(), e.getValue());
        }
        return spec.query(this::mapProperty).list();
    }

    public List<AvailablePropertyOption> findAvailable(
            UUID tenantId, LocalDate checkIn, LocalDate checkOut, long nights, UUID businessId) {
        StringBuilder sql = new StringBuilder("""
                SELECT p.id, p.code, p.name, p.district, p.business_id, b.name AS business_name,
                       p.max_guests, p.nightly_rate_try
                  FROM properties p
                  JOIN businesses b ON b.id = p.business_id
                 WHERE p.tenant_id = :tenantId
                   AND p.active = TRUE
                   AND NOT EXISTS (
                       SELECT 1
                         FROM reservations r
                        WHERE r.property_id = p.id
                          AND r.status IN ('HOLD', 'CONFIRMED', 'PAID_IN_FULL')
                          AND r.stay_period && daterange(:checkIn, :checkOut, '[)')
                   )
                   AND NOT EXISTS (
                       SELECT 1
                         FROM property_blocks pb
                        WHERE pb.property_id = p.id
                          AND pb.block_period && daterange(:checkIn, :checkOut, '[)')
                   )
                """);
        Map<String, Object> params = new HashMap<>();
        params.put("tenantId", tenantId);
        params.put("checkIn", Date.valueOf(checkIn));
        params.put("checkOut", Date.valueOf(checkOut));
        if (businessId != null) {
            sql.append(" AND p.business_id = :businessId");
            params.put("businessId", businessId);
        }
        sql.append(" ORDER BY b.name ASC, p.name ASC");

        var spec = jdbc.sql(sql.toString());
        for (Map.Entry<String, Object> e : params.entrySet()) {
            spec = spec.param(e.getKey(), e.getValue());
        }
        return spec.query((rs, rowNum) -> {
            BigDecimal rate = rs.getBigDecimal("nightly_rate_try").setScale(2, RoundingMode.HALF_UP);
            BigDecimal suggested = rate.multiply(BigDecimal.valueOf(nights)).setScale(2, RoundingMode.HALF_UP);
            return new AvailablePropertyOption(
                    rs.getObject("id", UUID.class),
                    rs.getString("code"),
                    rs.getString("name"),
                    rs.getString("district"),
                    rs.getObject("business_id", UUID.class),
                    rs.getString("business_name"),
                    rs.getInt("max_guests"),
                    rate,
                    suggested);
        }).list();
    }

    public Map<UUID, Set<UUID>> findOwnerUserIdsByPropertyIds(List<UUID> propertyIds) {
        if (propertyIds == null || propertyIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Set<UUID>> map = new HashMap<>();
        jdbc.sql("""
                SELECT property_id, owner_user_id
                  FROM owner_property_access
                 WHERE property_id IN (:ids)
                """)
                .param("ids", propertyIds)
                .query((rs, rowNum) -> {
                    UUID pid = rs.getObject("property_id", UUID.class);
                    UUID oid = rs.getObject("owner_user_id", UUID.class);
                    map.computeIfAbsent(pid, k -> new HashSet<>()).add(oid);
                    return null;
                })
                .list();
        return map;
    }

    public List<PropertyResponse> findAssignedToOwner(UUID tenantId, UUID ownerUserId) {
        return jdbc.sql(baseSelect() + """
                  JOIN owner_property_access opa ON opa.property_id = p.id
                 WHERE p.tenant_id = :tenantId
                   AND opa.owner_user_id = :ownerId
                 ORDER BY p.name ASC
                """)
                .param("tenantId", tenantId)
                .param("ownerId", ownerUserId)
                .query(this::mapProperty)
                .list();
    }

    public PropertyResponse update(
            UUID tenantId,
            UUID id,
            UUID businessId,
            String name,
            String district,
            int maxGuests,
            BigDecimal nightlyRateTry,
            BigDecimal weekendRateTry,
            BigDecimal depositRatio,
            boolean active,
            String description,
            String coverImageUrl,
            String housekeepingStatus,
            Instant housekeepingUpdatedAt) {
        jdbc.sql("""
                UPDATE properties
                   SET business_id = :businessId,
                       name = :name,
                       district = :district,
                       max_guests = :maxGuests,
                       nightly_rate_try = :rate,
                       weekend_rate_try = :weekendRate,
                       deposit_ratio = :ratio,
                       active = :active,
                       description = :description,
                       cover_image_url = :coverUrl,
                       housekeeping_status = :hkStatus,
                       housekeeping_updated_at = COALESCE(:hkUpdatedAt, housekeeping_updated_at)
                 WHERE id = :id AND tenant_id = :tenantId
                """)
                .param("businessId", businessId)
                .param("name", name)
                .param("district", district)
                .param("maxGuests", maxGuests)
                .param("rate", nightlyRateTry)
                .param("weekendRate", weekendRateTry)
                .param("ratio", depositRatio)
                .param("active", active)
                .param("description", description)
                .param("coverUrl", coverImageUrl)
                .param("hkStatus", housekeepingStatus)
                .param("hkUpdatedAt", housekeepingUpdatedAt != null ? Timestamp.from(housekeepingUpdatedAt) : null)
                .param("id", id)
                .param("tenantId", tenantId)
                .update();
        return findById(tenantId, id).orElseThrow();
    }

    public int updateHousekeepingStatus(UUID tenantId, UUID id, String status, Instant now) {
        return jdbc.sql("""
                UPDATE properties
                   SET housekeeping_status = :status,
                       housekeeping_updated_at = :now
                 WHERE id = :id AND tenant_id = :tenantId
                """)
                .param("status", status)
                .param("now", Timestamp.from(now))
                .param("id", id)
                .param("tenantId", tenantId)
                .update();
    }

    public List<BookedRange> findActiveRanges(UUID propertyId, LocalDate from, LocalDate to) {
        return jdbc.sql("""
                SELECT check_in, check_out, status
                  FROM (
                      SELECT lower(stay_period) AS check_in,
                             upper(stay_period) AS check_out,
                             status
                        FROM reservations
                       WHERE property_id = :propertyId
                         AND status IN ('HOLD', 'CONFIRMED', 'PAID_IN_FULL')
                         AND stay_period && daterange(:fromDate, :toDate, '[)')
                      UNION ALL
                      SELECT lower(block_period) AS check_in,
                             upper(block_period) AS check_out,
                             'BLOCKED' AS status
                        FROM property_blocks
                       WHERE property_id = :propertyId
                         AND block_period && daterange(:fromDate, :toDate, '[)')
                  ) ranges
                 ORDER BY check_in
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

    private String baseSelect() {
        return """
                SELECT p.id, p.tenant_id, p.business_id, b.name AS business_name,
                       p.code, p.slug, p.name, p.district, p.max_guests,
                       p.nightly_rate_try, p.weekend_rate_try, p.deposit_ratio, p.active,
                       p.description, p.cover_image_url, p.housekeeping_status, p.ical_token, p.created_at
                  FROM properties p
                  JOIN businesses b ON b.id = p.business_id
                """;
    }

    private PropertyResponse mapProperty(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new PropertyResponse(
                rs.getObject("id", UUID.class),
                rs.getObject("business_id", UUID.class),
                rs.getString("business_name"),
                rs.getString("code"),
                rs.getString("slug"),
                rs.getString("name"),
                rs.getString("district"),
                rs.getInt("max_guests"),
                rs.getBigDecimal("nightly_rate_try"),
                rs.getBigDecimal("deposit_ratio"),
                rs.getBoolean("active"),
                rs.getString("description"),
                rs.getString("cover_image_url"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getBigDecimal("weekend_rate_try"),
                rs.getString("housekeeping_status"),
                rs.getString("ical_token"));
    }
}
