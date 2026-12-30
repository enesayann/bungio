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

    public record PropertyWithTenant(UUID tenantId, PropertyResponse property) {}

    private final JdbcClient jdbc;

    public PropertyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public PropertyResponse insert(
            UUID id,
            UUID tenantId,
            String code,
            String slug,
            String name,
            String district,
            int maxGuests,
            BigDecimal nightlyRateTry,
            BigDecimal depositRatio,
            String description,
            String coverImageUrl,
            Instant now) {
        jdbc.sql("""
                INSERT INTO properties (
                    id, tenant_id, code, slug, name, district, max_guests,
                    nightly_rate_try, deposit_ratio, active, description, cover_image_url, created_at
                ) VALUES (
                    :id, :tenantId, :code, :slug, :name, :district, :maxGuests,
                    :rate, :ratio, TRUE, :description, :coverUrl, :now
                )
                """)
                .param("id", id)
                .param("tenantId", tenantId)
                .param("code", code)
                .param("slug", slug)
                .param("name", name)
                .param("district", district)
                .param("maxGuests", maxGuests)
                .param("rate", nightlyRateTry)
                .param("ratio", depositRatio)
                .param("description", description)
                .param("coverUrl", coverImageUrl)
                .param("now", Timestamp.from(now))
                .update();
        return new PropertyResponse(
                id,
                code,
                slug,
                name,
                district,
                maxGuests,
                nightlyRateTry,
                depositRatio,
                true,
                description,
                coverImageUrl,
                now);
    }

    public Optional<PropertyResponse> findById(UUID tenantId, UUID id) {
        return jdbc.sql(baseSelect() + " WHERE id = :id AND tenant_id = :tenantId")
                .param("id", id)
                .param("tenantId", tenantId)
                .query(this::mapProperty)
                .optional();
    }

    public Optional<PropertyWithTenant> findActiveBySlug(String slug) {
        return jdbc.sql(baseSelect() + " WHERE slug = :slug AND active = TRUE")
                .param("slug", slug)
                .query((rs, rowNum) -> new PropertyWithTenant(
                        rs.getObject("tenant_id", UUID.class), mapProperty(rs, rowNum)))
                .optional();
    }

    public List<PropertyResponse> findAll(UUID tenantId, boolean activeOnly) {
        String sql = baseSelect()
                + " WHERE tenant_id = :tenantId"
                + (activeOnly ? " AND active = TRUE" : "")
                + " ORDER BY created_at DESC";
        return jdbc.sql(sql).param("tenantId", tenantId).query(this::mapProperty).list();
    }

    public List<PropertyResponse> findAssignedToOwner(UUID tenantId, UUID ownerUserId) {
        return jdbc.sql("""
                SELECT p.id, p.tenant_id, p.code, p.slug, p.name, p.district, p.max_guests,
                       p.nightly_rate_try, p.deposit_ratio, p.active, p.description, p.cover_image_url, p.created_at
                  FROM properties p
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
            String name,
            String district,
            int maxGuests,
            BigDecimal nightlyRateTry,
            BigDecimal depositRatio,
            boolean active,
            String description,
            String coverImageUrl) {
        jdbc.sql("""
                UPDATE properties
                   SET name = :name,
                       district = :district,
                       max_guests = :maxGuests,
                       nightly_rate_try = :rate,
                       deposit_ratio = :ratio,
                       active = :active,
                       description = :description,
                       cover_image_url = :coverUrl
                 WHERE id = :id AND tenant_id = :tenantId
                """)
                .param("name", name)
                .param("district", district)
                .param("maxGuests", maxGuests)
                .param("rate", nightlyRateTry)
                .param("ratio", depositRatio)
                .param("active", active)
                .param("description", description)
                .param("coverUrl", coverImageUrl)
                .param("id", id)
                .param("tenantId", tenantId)
                .update();
        return findById(tenantId, id).orElseThrow();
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

    private String baseSelect() {
        return """
                SELECT id, tenant_id, code, slug, name, district, max_guests,
                       nightly_rate_try, deposit_ratio, active, description, cover_image_url, created_at
                  FROM properties
                """;
    }

    private PropertyResponse mapProperty(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new PropertyResponse(
                rs.getObject("id", UUID.class),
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
                rs.getTimestamp("created_at").toInstant());
    }
}
