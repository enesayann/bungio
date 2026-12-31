package com.villagov.ical;

import com.villagov.auth.TenantContext;
import com.villagov.block.BlockRepository;
import com.villagov.block.BlockRepository.DateRange;
import com.villagov.common.ApiException;
import com.villagov.ical.IcalDtos.CreateIcalFeedRequest;
import com.villagov.ical.IcalDtos.IcalFeedResponse;
import com.villagov.ical.IcalDtos.IcalSyncResultResponse;
import com.villagov.ical.IcalParser.ExportEvent;
import com.villagov.ical.IcalParser.ParsedEvent;
import com.villagov.outbox.OutboxService;
import com.villagov.property.AvailabilityCacheService;
import com.villagov.property.PropertyDtos.PropertyResponse;
import com.villagov.property.PropertyRepository;
import com.villagov.property.PropertyRepository.PropertyWithTenant;
import com.villagov.reservation.ReservationRepository;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class IcalSyncService {

    private static final Logger log = LoggerFactory.getLogger(IcalSyncService.class);
    private static final int MAX_ICS_BYTES = 2 * 1024 * 1024;

    private final JdbcClient jdbc;
    private final PropertyRepository propertyRepository;
    private final BlockRepository blockRepository;
    private final ReservationRepository reservationRepository;
    private final AvailabilityCacheService availabilityCache;
    private final OutboxService outboxService;
    private final TransactionTemplate txTemplate;
    private final Clock clock;
    private final ZoneId businessZoneId;
    private final boolean allowLocalUrls;
    private final boolean workersEnabled;
    private final HttpClient httpClient;

    public IcalSyncService(
            JdbcClient jdbc,
            PropertyRepository propertyRepository,
            BlockRepository blockRepository,
            ReservationRepository reservationRepository,
            AvailabilityCacheService availabilityCache,
            OutboxService outboxService,
            TransactionTemplate txTemplate,
            Clock clock,
            ZoneId businessZoneId,
            @Value("${villagov.ical.allow-local-urls:false}") boolean allowLocalUrls,
            @Value("${villagov.workers.enabled:true}") boolean workersEnabled) {
        this.jdbc = jdbc;
        this.propertyRepository = propertyRepository;
        this.blockRepository = blockRepository;
        this.reservationRepository = reservationRepository;
        this.availabilityCache = availabilityCache;
        this.outboxService = outboxService;
        this.txTemplate = txTemplate;
        this.clock = clock;
        this.businessZoneId = businessZoneId;
        this.allowLocalUrls = allowLocalUrls;
        this.workersEnabled = workersEnabled;
        this.httpClient = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    public String exportPropertyIcs(String icalToken) {
        PropertyWithTenant pwt = propertyRepository.findByIcalToken(icalToken)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "PROPERTY_NOT_FOUND", "Calendar feed not found."));
        Instant now = clock.instant();
        LocalDate from = LocalDate.ofInstant(now, businessZoneId).minusDays(30);
        LocalDate to = from.plusDays(400);

        List<ExportEvent> events = new ArrayList<>();
        // Export active reservations WITHOUT any guest name, phone, or financial data
        jdbc.sql("""
                SELECT id, lower(stay_period) AS check_in, upper(stay_period) AS check_out
                  FROM reservations
                 WHERE tenant_id = :tid
                   AND property_id = :pid
                   AND status IN ('HOLD', 'CONFIRMED', 'PAID_IN_FULL')
                   AND stay_period && daterange(:fromDate, :toDate, '[)')
                """)
                .param("tid", pwt.tenantId())
                .param("pid", pwt.property().id())
                .param("fromDate", java.sql.Date.valueOf(from))
                .param("toDate", java.sql.Date.valueOf(to))
                .query((rs, rowNum) -> new ExportEvent(
                        "res-" + rs.getObject("id", UUID.class),
                        rs.getDate("check_in").toLocalDate(),
                        rs.getDate("check_out").toLocalDate(),
                        "Reserved"))
                .list()
                .forEach(events::add);

        // Export manual maintenance/personal blocks only (avoid echoing imported iCal events back)
        blockRepository.listForTenant(pwt.tenantId(), pwt.property().id(), from, to).stream()
                .filter(b -> "MANUAL".equals(b.source()))
                .map(b -> new ExportEvent("blk-" + b.id(), b.startDate(), b.endDate(), "Blocked"))
                .forEach(events::add);

        return IcalParser.exportCalendar(pwt.property().name(), events, now);
    }

    public List<IcalFeedResponse> listFeeds(UUID propertyId) {
        UUID tenantId = TenantContext.requireTenantId();
        requireProperty(tenantId, propertyId);
        return jdbc.sql("""
                SELECT id, property_id, name, feed_url, last_synced_at, last_status, last_error,
                       imported_count, skipped_conflicts, created_at
                  FROM property_ical_feeds
                 WHERE tenant_id = :tid AND property_id = :pid
                 ORDER BY created_at DESC
                """)
                .param("tid", tenantId)
                .param("pid", propertyId)
                .query(this::mapFeed)
                .list();
    }

    public IcalFeedResponse addFeed(UUID propertyId, CreateIcalFeedRequest req) {
        UUID tenantId = TenantContext.requireTenantId();
        requireProperty(tenantId, propertyId);
        URI validated = validateFeedUrl(req.feedUrl().trim());
        UUID id = UUID.randomUUID();
        Instant now = clock.instant();
        String name = req.name().trim();
        jdbc.sql("""
                INSERT INTO property_ical_feeds (
                    id, tenant_id, property_id, name, feed_url, last_status, imported_count, created_at
                ) VALUES (
                    :id, :tid, :pid, :name, :url, 'PENDING', 0, :now
                )
                """)
                .param("id", id)
                .param("tid", tenantId)
                .param("pid", propertyId)
                .param("name", name)
                .param("url", validated.toString())
                .param("now", Timestamp.from(now))
                .update();
        return new IcalFeedResponse(id, propertyId, name, validated.toString(), null, "PENDING", null, 0, 0, now);
    }

    public void deleteFeed(UUID propertyId, UUID feedId) {
        UUID tenantId = TenantContext.requireTenantId();
        txTemplate.executeWithoutResult(status -> {
            blockRepository.deleteByFeedId(tenantId, feedId);
            int deleted = jdbc.sql("""
                    DELETE FROM property_ical_feeds
                     WHERE id = :fid AND property_id = :pid AND tenant_id = :tid
                    """)
                    .param("fid", feedId)
                    .param("pid", propertyId)
                    .param("tid", tenantId)
                    .update();
            if (deleted == 0) {
                throw new ApiException(HttpStatus.NOT_FOUND, "ICAL_FEED_NOT_FOUND", "iCal feed not found.");
            }
        });
        availabilityCache.evictProperty(propertyId);
    }

    public IcalSyncResultResponse syncFeed(UUID propertyId, UUID feedId) {
        UUID tenantId = TenantContext.requireTenantId();
        return syncFeedInternal(tenantId, propertyId, feedId);
    }

    @Scheduled(fixedDelayString = "${villagov.workers.ical-sync-interval-ms:1800000}")
    public void scheduledSyncAll() {
        if (!workersEnabled) {
            return;
        }
        record FeedRef(UUID tenantId, UUID propertyId, UUID feedId) {}
        List<FeedRef> feeds = jdbc.sql("SELECT tenant_id, property_id, id FROM property_ical_feeds LIMIT 200")
                .query((rs, rowNum) -> new FeedRef(
                        rs.getObject("tenant_id", UUID.class),
                        rs.getObject("property_id", UUID.class),
                        rs.getObject("id", UUID.class)))
                .list();
        for (FeedRef ref : feeds) {
            try {
                syncFeedInternal(ref.tenantId(), ref.propertyId(), ref.feedId());
            } catch (Exception ex) {
                log.warn("Scheduled iCal sync failed for feed {}: {}", ref.feedId(), ex.getMessage());
            }
        }
    }

    private IcalSyncResultResponse syncFeedInternal(UUID tenantId, UUID propertyId, UUID feedId) {
        IcalFeedResponse feed = jdbc.sql("""
                SELECT id, property_id, name, feed_url, last_synced_at, last_status, last_error,
                       imported_count, skipped_conflicts, created_at
                  FROM property_ical_feeds
                 WHERE id = :fid AND property_id = :pid AND tenant_id = :tid
                """)
                .param("fid", feedId)
                .param("pid", propertyId)
                .param("tid", tenantId)
                .query(this::mapFeed)
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ICAL_FEED_NOT_FOUND", "iCal feed not found."));

        Instant now = clock.instant();
        LocalDate today = LocalDate.ofInstant(now, businessZoneId);

        String icsBody;
        try {
            URI uri = validateFeedUrl(feed.feedUrl());
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(uri)
                    .timeout(Duration.ofSeconds(8))
                    .header("Accept", "text/calendar, text/plain;q=0.9, */*;q=0.5")
                    .GET()
                    .build();
            HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                try (InputStream ignored = response.body()) {
                    throw new IOException("HTTP " + response.statusCode());
                }
            }
            byte[] payloadBytes = readBounded(response.body(), MAX_ICS_BYTES);
            icsBody = new String(payloadBytes, StandardCharsets.UTF_8);
        } catch (ApiException ex) {
            recordFeedError(feedId, tenantId, ex.getMessage(), now);
            throw ex;
        } catch (Exception ex) {
            recordFeedError(feedId, tenantId, ex.getMessage(), now);
            throw new ApiException(
                    HttpStatus.BAD_GATEWAY, "ICAL_SYNC_FAILED", "Could not fetch external iCal feed.");
        }

        List<ParsedEvent> parsed;
        try {
            parsed = IcalParser.parseEvents(icsBody);
        } catch (IllegalArgumentException ex) {
            recordFeedError(feedId, tenantId, ex.getMessage(), now);
            throw new ApiException(
                    HttpStatus.BAD_GATEWAY,
                    "ICAL_INVALID_PAYLOAD",
                    "External iCal feed did not return a valid VCALENDAR document.");
        }

        String previousConflictSig = jdbc.sql("""
                SELECT last_conflict_signature
                  FROM property_ical_feeds
                 WHERE id = :fid AND property_id = :pid AND tenant_id = :tid
                """)
                .param("fid", feedId)
                .param("pid", propertyId)
                .param("tid", tenantId)
                .query(String.class)
                .optional()
                .orElse(null);

        int[] counts = txTemplate.execute(status -> {
            reservationRepository.lockPropertyForBooking(propertyId);
            blockRepository.deleteByFeedId(tenantId, feedId);

            List<DateRange> reservationRanges = blockRepository.findActiveReservationRanges(tenantId, propertyId, today);
            List<DateRange> occupiedRanges = new ArrayList<>(reservationRanges);
            occupiedRanges.addAll(blockRepository.findBlockRanges(tenantId, propertyId, today));

            LocalDate maxImportDate = today.plusYears(2);
            int imported = 0;
            int skipped = 0;
            List<String> conflictKeys = new ArrayList<>();
            for (ParsedEvent ev : parsed) {
                // Skip events originally exported by Villagov to avoid echo conflicts on re-import
                if (ev.uid() != null && ev.uid().toLowerCase(Locale.ROOT).endsWith("@villagov.local")) {
                    continue;
                }
                if (!ev.endDate().isAfter(today)) {
                    continue;
                }
                LocalDate effectiveStart = ev.startDate().isBefore(today) ? today : ev.startDate();
                LocalDate effectiveEnd = clampImportEnd(ev.endDate(), maxImportDate);
                if (!effectiveEnd.isAfter(effectiveStart)) {
                    continue;
                }

                // Count conflicts strictly against active Villagov reservations (not feed-vs-feed blocks)
                boolean overlapsReservation = reservationRanges.stream()
                        .anyMatch(r -> r.overlaps(effectiveStart, effectiveEnd));
                if (overlapsReservation) {
                    skipped++;
                    conflictKeys.add(effectiveStart + ".." + effectiveEnd);
                }

                // Subtract occupied ranges so non-overlapping nights of a partially overlapping event still get blocked
                List<DateRange> freeSegments = subtractOccupiedRanges(effectiveStart, effectiveEnd, occupiedRanges);
                for (DateRange seg : freeSegments) {
                    try {
                        String reason = feed.name() + ": " + ev.summary();
                        if (reason.length() > 160) {
                            reason = reason.substring(0, 160);
                        }
                        blockRepository.insert(
                                UUID.randomUUID(),
                                tenantId,
                                propertyId,
                                seg.startDate(),
                                seg.endDate(),
                                reason,
                                "ICAL",
                                feedId,
                                ev.uid(),
                                now);
                        occupiedRanges.add(seg);
                        imported++;
                    } catch (DataAccessException ex) {
                        log.debug("Skipped overlapping iCal segment {}..{} for feed {}", seg.startDate(), seg.endDate(), feedId);
                    }
                }
            }

            String conflictSig = conflictKeys.isEmpty()
                    ? null
                    : conflictKeys.stream().distinct().sorted().collect(Collectors.joining(","));
            if (conflictSig != null && conflictSig.length() > 512) {
                conflictSig = conflictSig.substring(0, 512);
            }

            jdbc.sql("""
                    UPDATE property_ical_feeds
                       SET last_synced_at = :now,
                           last_status = 'OK',
                           last_error = NULL,
                           imported_count = :imported,
                           skipped_conflicts = :skipped,
                           last_conflict_signature = :conflictSig
                     WHERE id = :fid AND tenant_id = :tid
                    """)
                    .param("now", Timestamp.from(now))
                    .param("imported", imported)
                    .param("skipped", skipped)
                    .param("conflictSig", conflictSig)
                    .param("fid", feedId)
                    .param("tid", tenantId)
                    .update();

            if (skipped > 0 && !Objects.equals(conflictSig, previousConflictSig)) {
                log.warn(
                        "iCal sync detected {} overlapping reservation conflict(s) for property {} feed {}",
                        skipped,
                        propertyId,
                        feedId);
                outboxService.enqueueForTenant(
                        tenantId,
                        "PROPERTY",
                        propertyId,
                        "ICAL_SYNC_CONFLICT_DETECTED",
                        Map.of(
                                "propertyId", propertyId.toString(),
                                "feedId", feedId.toString(),
                                "feedName", feed.name(),
                                "skippedConflicts", skipped,
                                "importedCount", imported,
                                "conflictSignature", conflictSig != null ? conflictSig : ""));
            }
            return new int[] {imported, skipped};
        });

        availabilityCache.evictProperty(propertyId);
        IcalFeedResponse refreshed = jdbc.sql("""
                SELECT id, property_id, name, feed_url, last_synced_at, last_status, last_error,
                       imported_count, skipped_conflicts, created_at
                  FROM property_ical_feeds
                 WHERE id = :fid AND tenant_id = :tid
                """)
                .param("fid", feedId)
                .param("tid", tenantId)
                .query(this::mapFeed)
                .single();
        return new IcalSyncResultResponse(refreshed, counts[0], counts[1]);
    }

    public URI validateFeedUrl(String rawUrl) {
        URI uri;
        try {
            uri = URI.create(rawUrl);
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "ICAL_URL_NOT_ALLOWED", "Invalid iCal URL.");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "ICAL_URL_NOT_ALLOWED", "iCal URL missing host.");
        }
        if (!allowLocalUrls && !"https".equals(scheme)) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY, "ICAL_URL_NOT_ALLOWED", "External iCal URLs must use HTTPS.");
        }
        if (allowLocalUrls && !"https".equals(scheme) && !"http".equals(scheme)) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY, "ICAL_URL_NOT_ALLOWED", "iCal URL must use HTTP or HTTPS.");
        }
        if (!allowLocalUrls) {
            try {
                InetAddress[] addrs = InetAddress.getAllByName(host);
                for (InetAddress addr : addrs) {
                    byte[] raw = addr.getAddress();
                    boolean isIpv6UniqueLocal = raw.length == 16 && (raw[0] & 0xfe) == 0xfc;
                    boolean isIpv4Cgnat = raw.length == 4 && (raw[0] & 0xff) == 100 && (raw[1] & 0xc0) == 64;
                    if (addr.isAnyLocalAddress()
                            || addr.isLoopbackAddress()
                            || addr.isLinkLocalAddress()
                            || addr.isSiteLocalAddress()
                            || addr.isMulticastAddress()
                            || isIpv6UniqueLocal
                            || isIpv4Cgnat) {
                        throw new ApiException(
                                HttpStatus.UNPROCESSABLE_ENTITY,
                                "ICAL_URL_NOT_ALLOWED",
                                "Private or internal iCal URLs are blocked.");
                    }
                }
            } catch (ApiException ex) {
                throw ex;
            } catch (Exception ex) {
                throw new ApiException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        "ICAL_URL_NOT_ALLOWED",
                        "Could not resolve iCal host.");
            }
        }
        return uri;
    }

    private void recordFeedError(UUID feedId, UUID tenantId, String message, Instant now) {
        String safe = (message == null || message.isBlank()) ? "Sync failed" : message;
        if (safe.length() > 250) {
            safe = safe.substring(0, 250);
        }
        jdbc.sql("""
                UPDATE property_ical_feeds
                   SET last_synced_at = :now,
                       last_status = 'ERROR',
                       last_error = :err
                 WHERE id = :fid AND tenant_id = :tid
                """)
                .param("now", Timestamp.from(now))
                .param("err", safe)
                .param("fid", feedId)
                .param("tid", tenantId)
                .update();
    }

    private PropertyResponse requireProperty(UUID tenantId, UUID propertyId) {
        return propertyRepository.findById(tenantId, propertyId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "PROPERTY_NOT_FOUND", "Property not found: " + propertyId));
    }

    public static LocalDate clampImportEnd(LocalDate endDate, LocalDate maxImportDate) {
        return endDate.isAfter(maxImportDate) ? maxImportDate : endDate;
    }

    public static List<DateRange> subtractOccupiedRanges(
            LocalDate start, LocalDate end, List<DateRange> occupied) {
        List<DateRange> result = new ArrayList<>();
        LocalDate segStart = null;
        for (LocalDate day = start; day.isBefore(end); day = day.plusDays(1)) {
            final LocalDate cur = day;
            boolean blocked = occupied.stream()
                    .anyMatch(r -> !cur.isBefore(r.startDate()) && cur.isBefore(r.endDate()));
            if (!blocked) {
                if (segStart == null) {
                    segStart = cur;
                }
            } else if (segStart != null) {
                result.add(new DateRange(segStart, cur));
                segStart = null;
            }
        }
        if (segStart != null) {
            result.add(new DateRange(segStart, end));
        }
        return result;
    }

    private static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
        try (InputStream stream = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int total = 0;
            int read;
            while ((read = stream.read(buf)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new IOException("iCal payload exceeds 2 MB limit");
                }
                out.write(buf, 0, read);
            }
            return out.toByteArray();
        }
    }

    private IcalFeedResponse mapFeed(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        Timestamp synced = rs.getTimestamp("last_synced_at");
        return new IcalFeedResponse(
                rs.getObject("id", UUID.class),
                rs.getObject("property_id", UUID.class),
                rs.getString("name"),
                rs.getString("feed_url"),
                synced != null ? synced.toInstant() : null,
                rs.getString("last_status"),
                rs.getString("last_error"),
                rs.getInt("imported_count"),
                rs.getInt("skipped_conflicts"),
                rs.getTimestamp("created_at").toInstant());
    }
}
