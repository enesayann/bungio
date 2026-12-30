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
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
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

    private final PropertyRepository repository;
    private final BusinessService businessService;
    private final AvailabilityCacheService cache;
    private final Clock clock;

    public PropertyService(
            PropertyRepository repository,
            BusinessService businessService,
            AvailabilityCacheService cache,
            Clock clock) {
        this.repository = repository;
        this.businessService = businessService;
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
        String slug = AuthService.slugify(req.name().trim(), id.toString().substring(0, 6));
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
                ratio,
                trimOrNull(req.description()),
                trimOrNull(req.coverImageUrl()),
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
        return new AvailablePropertiesResponse(checkIn, checkOut, nights, options);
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
        BigDecimal ratio = req.depositRatio() != null
                ? req.depositRatio().setScale(2, RoundingMode.HALF_UP)
                : existing.depositRatio();
        boolean active = req.active() != null ? req.active() : existing.active();
        String description = req.description() != null ? trimOrNull(req.description()) : existing.description();
        String coverUrl = req.coverImageUrl() != null ? trimOrNull(req.coverImageUrl()) : existing.coverImageUrl();

        PropertyResponse updated = repository.update(
                tenantId, propertyId, businessId, name, district, maxGuests, rate, ratio, active, description, coverUrl);
        if (active != existing.active()) {
            evictAfterCommit(propertyId);
        }
        return updated;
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
