package com.villagov.block;

import com.villagov.block.BlockDtos.BlockResponse;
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
public class BlockRepository {

    public record DateRange(LocalDate startDate, LocalDate endDate) {
        public boolean overlaps(LocalDate from, LocalDate to) {
            return startDate.isBefore(to) && from.isBefore(endDate);
        }
    }

    private final JdbcClient jdbc;

    public BlockRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public BlockResponse insert(
            UUID id,
            UUID tenantId,
            UUID propertyId,
            LocalDate startDate,
            LocalDate endDate,
            String reason,
            String source,
            UUID feedId,
            String externalUid,
            Instant now) {
        jdbc.sql("""
                INSERT INTO property_blocks (
                    id, tenant_id, property_id, block_period, reason, source, feed_id, external_uid, created_at
                ) VALUES (
                    :id, :tenantId, :propertyId, daterange(:startDate, :endDate, '[)'),
                    :reason, :source, :feedId, :externalUid, :now
                )
                """)
                .param("id", id)
                .param("tenantId", tenantId)
                .param("propertyId", propertyId)
                .param("startDate", Date.valueOf(startDate))
                .param("endDate", Date.valueOf(endDate))
                .param("reason", reason)
                .param("source", source)
                .param("feedId", feedId)
                .param("externalUid", externalUid)
                .param("now", Timestamp.from(now))
                .update();
        return new BlockResponse(id, propertyId, startDate, endDate, reason, source, feedId, externalUid, now);
    }

    public Optional<BlockResponse> findById(UUID tenantId, UUID id) {
        return jdbc.sql(baseSelect() + " WHERE b.id = :id AND b.tenant_id = :tenantId")
                .param("id", id)
                .param("tenantId", tenantId)
                .query(this::mapRow)
                .optional();
    }

    public List<BlockResponse> listForTenant(UUID tenantId, UUID propertyId, LocalDate from, LocalDate to) {
        StringBuilder sql = new StringBuilder(baseSelect()).append(" WHERE b.tenant_id = :tenantId");
        Map<String, Object> params = new HashMap<>();
        params.put("tenantId", tenantId);
        if (propertyId != null) {
            sql.append(" AND b.property_id = :propertyId");
            params.put("propertyId", propertyId);
        }
        if (from != null && to != null && to.isAfter(from)) {
            sql.append(" AND b.block_period && daterange(:fromDate, :toDate, '[)')");
            params.put("fromDate", Date.valueOf(from));
            params.put("toDate", Date.valueOf(to));
        }
        sql.append(" ORDER BY lower(b.block_period) ASC, b.created_at ASC");

        var spec = jdbc.sql(sql.toString());
        for (Map.Entry<String, Object> e : params.entrySet()) {
            spec = spec.param(e.getKey(), e.getValue());
        }
        return spec.query(this::mapRow).list();
    }

    public List<BlockResponse> findOverlappingForCalendar(
            UUID tenantId, LocalDate from, LocalDate to, UUID businessId) {
        StringBuilder sql = new StringBuilder("""
                SELECT b.id, b.property_id, lower(b.block_period) AS start_date,
                       upper(b.block_period) AS end_date, b.reason, b.source,
                       b.feed_id, b.external_uid, b.created_at
                  FROM property_blocks b
                  JOIN properties p ON p.id = b.property_id
                 WHERE b.tenant_id = :tenantId
                   AND b.block_period && daterange(:fromDate, :toDate, '[)')
                """);
        Map<String, Object> params = new HashMap<>();
        params.put("tenantId", tenantId);
        params.put("fromDate", Date.valueOf(from));
        params.put("toDate", Date.valueOf(to));
        if (businessId != null) {
            sql.append(" AND p.business_id = :businessId");
            params.put("businessId", businessId);
        }
        sql.append(" ORDER BY lower(b.block_period) ASC, b.created_at ASC");

        var spec = jdbc.sql(sql.toString());
        for (Map.Entry<String, Object> e : params.entrySet()) {
            spec = spec.param(e.getKey(), e.getValue());
        }
        return spec.query(this::mapRow).list();
    }

    public boolean hasOverlap(UUID tenantId, UUID propertyId, LocalDate from, LocalDate to) {
        Integer cnt = jdbc.sql("""
                SELECT COUNT(*)
                  FROM property_blocks
                 WHERE tenant_id = :tenantId
                   AND property_id = :propertyId
                   AND block_period && daterange(:fromDate, :toDate, '[)')
                """)
                .param("tenantId", tenantId)
                .param("propertyId", propertyId)
                .param("fromDate", Date.valueOf(from))
                .param("toDate", Date.valueOf(to))
                .query(Integer.class)
                .single();
        return cnt != null && cnt > 0;
    }

    public boolean hasActiveReservationOverlap(UUID tenantId, UUID propertyId, LocalDate from, LocalDate to) {
        Integer cnt = jdbc.sql("""
                SELECT COUNT(*)
                  FROM reservations
                 WHERE tenant_id = :tenantId
                   AND property_id = :propertyId
                   AND status IN ('HOLD', 'CONFIRMED', 'PAID_IN_FULL')
                   AND stay_period && daterange(:fromDate, :toDate, '[)')
                """)
                .param("tenantId", tenantId)
                .param("propertyId", propertyId)
                .param("fromDate", Date.valueOf(from))
                .param("toDate", Date.valueOf(to))
                .query(Integer.class)
                .single();
        return cnt != null && cnt > 0;
    }

    public int deleteById(UUID tenantId, UUID id) {
        return jdbc.sql("DELETE FROM property_blocks WHERE id = :id AND tenant_id = :tenantId")
                .param("id", id)
                .param("tenantId", tenantId)
                .update();
    }

    public int deleteByFeedId(UUID tenantId, UUID feedId) {
        return jdbc.sql("DELETE FROM property_blocks WHERE feed_id = :feedId AND tenant_id = :tenantId AND source = 'ICAL'")
                .param("feedId", feedId)
                .param("tenantId", tenantId)
                .update();
    }

    public List<DateRange> findActiveReservationRanges(UUID tenantId, UUID propertyId, LocalDate fromDate) {
        return jdbc.sql("""
                SELECT lower(stay_period) AS start_date, upper(stay_period) AS end_date
                  FROM reservations
                 WHERE tenant_id = :tenantId
                   AND property_id = :propertyId
                   AND status IN ('HOLD', 'CONFIRMED', 'PAID_IN_FULL')
                   AND upper(stay_period) > :fromDate
                 ORDER BY lower(stay_period) ASC
                """)
                .param("tenantId", tenantId)
                .param("propertyId", propertyId)
                .param("fromDate", Date.valueOf(fromDate))
                .query((rs, rowNum) -> new DateRange(
                        rs.getDate("start_date").toLocalDate(),
                        rs.getDate("end_date").toLocalDate()))
                .list();
    }

    public List<DateRange> findBlockRanges(UUID tenantId, UUID propertyId, LocalDate fromDate) {
        return jdbc.sql("""
                SELECT lower(block_period) AS start_date, upper(block_period) AS end_date
                  FROM property_blocks
                 WHERE tenant_id = :tenantId
                   AND property_id = :propertyId
                   AND upper(block_period) > :fromDate
                 ORDER BY lower(block_period) ASC
                """)
                .param("tenantId", tenantId)
                .param("propertyId", propertyId)
                .param("fromDate", Date.valueOf(fromDate))
                .query((rs, rowNum) -> new DateRange(
                        rs.getDate("start_date").toLocalDate(),
                        rs.getDate("end_date").toLocalDate()))
                .list();
    }

    private String baseSelect() {
        return """
                SELECT b.id, b.property_id, lower(b.block_period) AS start_date,
                       upper(b.block_period) AS end_date, b.reason, b.source,
                       b.feed_id, b.external_uid, b.created_at
                  FROM property_blocks b
                """;
    }

    private BlockResponse mapRow(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new BlockResponse(
                rs.getObject("id", UUID.class),
                rs.getObject("property_id", UUID.class),
                rs.getDate("start_date").toLocalDate(),
                rs.getDate("end_date").toLocalDate(),
                rs.getString("reason"),
                rs.getString("source"),
                rs.getObject("feed_id", UUID.class),
                rs.getString("external_uid"),
                rs.getTimestamp("created_at").toInstant());
    }
}
