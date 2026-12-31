package com.villagov.property;

import com.villagov.auth.AuthService;
import com.villagov.auth.TenantContext;
import com.villagov.business.BusinessService;
import com.villagov.common.ApiException;
import com.villagov.property.PropertyDtos.AvailabilityResponse;
import com.villagov.property.PropertyDtos.AvailablePropertiesResponse;
import com.villagov.property.PropertyDtos.AvailablePropertyOption;
import com.villagov.property.PropertyDtos.BookedRange;
import com.villagov.property.PropertyDtos.CreatePropertyRequest;
import com.villagov.property.PropertyDtos.PropertyResponse;
import com.villagov.property.PropertyDtos.UpdatePropertyRequest;
import com.villagov.property.PropertyRepository.PropertyWithTenant;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class PropertyService {

    private static final Set<String> VALID_HOUSEKEEPING = Set.of("READY", "NEEDS_CLEANING", "IN_PROGRESS");
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final PropertyRepository repository;
    private final BusinessService businessService;
    private final PricingService pricingService;
    private final AvailabilityCacheService cache;
    private final Clock clock;

    public PropertyService(
            PropertyRepository repository,
            BusinessService businessService,
            PricingService pricingService,
            AvailabilityCacheService cache,
            Clock clock) {
        this.repository = repository;
        this.businessService = businessService;
        this.pricingService = pricingService;
        this.cache = cache;
        this.clock = clock;
    }

    @Transactional
    public PropertyResponse create(CreatePropertyRequest req) {
        UUID tenantId = TenantContext.requireTenantId();
        UUID businessId = businessService.resolveBusinessIdForNewProperty(tenantId, req.businessId());
        UUID id = UUID.randomUUID();
        BigDecimal ratio = req.depositRatio() != null
                ? req.depositRatio().setScale(2, RoundingMode.HALF_UP)
                : new BigDecimal("0.30");
        BigDecimal rate = req.nightlyRateTry().setScale(2, RoundingMode.HALF_UP);
        BigDecimal weekendRate = req.weekendRateTry() != null
                ? req.weekendRateTry().setScale(2, RoundingMode.HALF_UP)
                : null;
        String slug = AuthService.slugify(req.name().trim(), id.toString().substring(0, 6));
        String icalToken = generateIcalToken();
        return repository.insert(
                id,
                tenantId,
                businessId,
                req.code().trim().toUpperCase(),
                slug,
                req.name().trim(),
                req.district().trim(),
                req.maxGuests(),
                rate,
                weekendRate,
                ratio,
                trimOrNull(req.description()),
                trimOrNull(req.coverImageUrl()),
                icalToken,
                clock.instant());
    }

    public List<PropertyResponse> list(boolean activeOnly) {
        return list(activeOnly, null);
    }

    public List<PropertyResponse> list(boolean activeOnly, UUID businessId) {
        UUID tenantId = TenantContext.requireTenantId();
        if (businessId != null) {
            businessService.requireBelongsToTenant(tenantId, businessId);
        }
        return repository.findAll(tenantId, activeOnly, businessId);
    }

    public AvailablePropertiesResponse findAvailable(LocalDate checkIn, LocalDate checkOut, UUID businessId) {
        UUID tenantId = TenantContext.requireTenantId();
        long nights = ChronoUnit.DAYS.between(checkIn, checkOut);
        if (nights < 1 || nights > 60) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_STAY_PERIOD",
                    "Stay must be between 1 and 60 nights (checkOut > checkIn).");
        }
        if (businessId != null) {
            businessService.requireBelongsToTenant(tenantId, businessId);
        }
        List<AvailablePropertyOption> options =
                repository.findAvailable(tenantId, checkIn, checkOut, nights, businessId);
        // Apply dynamic weekend & holiday pricing overrides so Boş Yer Bul quotes match checkout
        List<AvailablePropertyOption> priced = options.stream()
                .map(opt -> {
                    PropertyResponse prop = repository.findById(tenantId, opt.id()).orElse(null);
                    if (prop == null) {
                        return opt;
                    }
                    BigDecimal total = pricingService.calculateQuote(tenantId, prop, checkIn, checkOut).totalAmountTry();
                    return new AvailablePropertyOption(
                            opt.id(),
                            opt.code(),
                            opt.name(),
                            opt.district(),
                            opt.businessId(),
                            opt.businessName(),
                            opt.maxGuests(),
                            opt.nightlyRateTry(),
                            total);
                })
                .toList();
        return new AvailablePropertiesResponse(checkIn, checkOut, nights, priced);
    }

    public List<AvailablePropertyOption> findAvailableRaw(
            UUID tenantId, LocalDate checkIn, LocalDate checkOut, UUID businessId) {
        long nights = Math.max(1L, ChronoUnit.DAYS.between(checkIn, checkOut));
        return repository.findAvailable(tenantId, checkIn, checkOut, nights, businessId);
    }

    public Map<UUID, Set<UUID>> findOwnerUserIdsByPropertyIds(List<UUID> propertyIds) {
        return repository.findOwnerUserIdsByPropertyIds(propertyIds);
    }

    public PropertyResponse getOrThrow(UUID propertyId) {
        return repository.findById(TenantContext.requireTenantId(), propertyId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "PROPERTY_NOT_FOUND", "Property not found: " + propertyId));
    }

    public PropertyWithTenant getActiveBySlugOrThrow(String slug) {
        return repository.findActiveBySlug(slug)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "PROPERTY_NOT_FOUND", "Active property not found: " + slug));
    }

    @Transactional
    public PropertyResponse update(UUID propertyId, UpdatePropertyRequest req) {
        UUID tenantId = TenantContext.requireTenantId();
        PropertyResponse existing = getOrThrow(propertyId);
        UUID businessId = existing.businessId();
        if (req.businessId() != null) {
            businessService.requireBelongsToTenant(tenantId, req.businessId());
            businessId = req.businessId();
        }
        String name = req.name() != null && !req.name().isBlank() ? req.name().trim() : existing.name();
        String district = req.district() != null && !req.district().isBlank()
                ? req.district().trim()
                : existing.district();
        int maxGuests = req.maxGuests() != null ? req.maxGuests() : existing.maxGuests();
        BigDecimal rate = req.nightlyRateTry() != null
                ? req.nightlyRateTry().setScale(2, RoundingMode.HALF_UP)
                : existing.nightlyRateTry();
        BigDecimal weekendRate = Boolean.TRUE.equals(req.clearWeekendRate())
                ? null
                : (req.weekendRateTry() != null
                        ? req.weekendRateTry().setScale(2, RoundingMode.HALF_UP)
                        : existing.weekendRateTry());
        BigDecimal ratio = req.depositRatio() != null
                ? req.depositRatio().setScale(2, RoundingMode.HALF_UP)
                : existing.depositRatio();
        boolean active = req.active() != null ? req.active() : existing.active();
        String description = req.description() != null ? trimOrNull(req.description()) : existing.description();
        String coverUrl = req.coverImageUrl() != null ? trimOrNull(req.coverImageUrl()) : existing.coverImageUrl();
        String hkStatus = existing.housekeepingStatus() != null ? existing.housekeepingStatus() : "READY";
        Instant hkUpdatedAt = null;
        if (req.housekeepingStatus() != null && !req.housekeepingStatus().isBlank()) {
            String normalized = req.housekeepingStatus().trim().toUpperCase();
            if (!VALID_HOUSEKEEPING.contains(normalized)) {
                throw new ApiException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        "INVALID_HOUSEKEEPING_STATUS",
                        "Housekeeping status must be READY, NEEDS_CLEANING, or IN_PROGRESS.");
            }
            hkStatus = normalized;
            hkUpdatedAt = clock.instant();
        }

        PropertyResponse updated = repository.update(
                tenantId,
                propertyId,
                businessId,
                name,
                district,
                maxGuests,
                rate,
                weekendRate,
                ratio,
                active,
                description,
                coverUrl,
                hkStatus,
                hkUpdatedAt);
        if (active != existing.active()) {
            evictAfterCommit(propertyId);
        }
        return updated;
    }

    @Transactional
    public PropertyResponse updateHousekeeping(UUID propertyId, String rawStatus) {
        UUID tenantId = TenantContext.requireTenantId();
        getOrThrow(propertyId);
        String normalized = rawStatus == null ? "" : rawStatus.trim().toUpperCase();
        if (!VALID_HOUSEKEEPING.contains(normalized)) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_HOUSEKEEPING_STATUS",
                    "Housekeeping status must be READY, NEEDS_CLEANING, or IN_PROGRESS.");
        }
        repository.updateHousekeepingStatus(tenantId, propertyId, normalized, clock.instant());
        return getOrThrow(propertyId);
    }

    private static String generateIcalToken() {
        byte[] bytes = new byte[24];
        SECURE_RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private void evictAfterCommit(UUID propertyId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    cache.evictProperty(propertyId);
                }
            });
        } else {
            cache.evictProperty(propertyId);
        }
    }

    public AvailabilityResponse getAvailability(UUID propertyId, LocalDate from, LocalDate to) {
        getOrThrow(propertyId);
        return computeAvailabilityUnchecked(propertyId, from, to);
    }

    public AvailabilityResponse computeAvailabilityUnchecked(UUID propertyId, LocalDate from, LocalDate to) {
        if (!to.isAfter(from) || ChronoUnit.DAYS.between(from, to) > 180) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_DATE_RANGE",
                    "'to' must be after 'from' and span at most 180 days.");
        }
        String version = cache.currentVersion(propertyId);
        Optional<AvailabilityResponse> cached = cache.get(propertyId, version, from, to);
        if (cached.isPresent()) {
            return cached.get();
        }

        List<BookedRange> occupied = repository.findActiveRanges(propertyId, from, to);
        List<LocalDate> available = new ArrayList<>();
        for (LocalDate d = from; d.isBefore(to); d = d.plusDays(1)) {
            final LocalDate day = d;
            boolean blocked = occupied.stream()
                    .anyMatch(r -> !day.isBefore(r.checkIn()) && day.isBefore(r.checkOut()));
            if (!blocked) {
                available.add(day);
            }
        }
        AvailabilityResponse response = new AvailabilityResponse(propertyId, from, to, false, occupied, available);
        cache.put(version, response);
        return response;
    }

    private static String trimOrNull(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }
}
