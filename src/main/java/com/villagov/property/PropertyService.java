package com.villagov.property;

import com.villagov.auth.AuthService;
import com.villagov.auth.TenantContext;
import com.villagov.common.ApiException;
import com.villagov.property.PropertyDtos.AvailabilityResponse;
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
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class PropertyService {

    private final PropertyRepository repository;
    private final AvailabilityCacheService cache;
    private final Clock clock;

    public PropertyService(
            PropertyRepository repository, AvailabilityCacheService cache, Clock clock) {
        this.repository = repository;
        this.cache = cache;
        this.clock = clock;
    }

    @Transactional
    public PropertyResponse create(CreatePropertyRequest req) {
        UUID tenantId = TenantContext.requireTenantId();
        UUID id = UUID.randomUUID();
        BigDecimal ratio = req.depositRatio() != null
                ? req.depositRatio().setScale(2, RoundingMode.HALF_UP)
                : new BigDecimal("0.30");
        BigDecimal rate = req.nightlyRateTry().setScale(2, RoundingMode.HALF_UP);
        String slug = AuthService.slugify(req.name().trim(), id.toString().substring(0, 6));
        return repository.insert(
                id,
                tenantId,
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
        return repository.findAll(TenantContext.requireTenantId(), activeOnly);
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
                tenantId, propertyId, name, district, maxGuests, rate, ratio, active, description, coverUrl);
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
