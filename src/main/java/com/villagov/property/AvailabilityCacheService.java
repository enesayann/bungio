package com.villagov.property;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.villagov.property.PropertyDtos.AvailabilityResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Short-TTL Redis cache for property availability calendars.
 * Uses an O(1) per-property version counter (INCR) for invalidation instead of blocking KEYS scans.
 * Callers capture currentVersion(...) BEFORE querying PostgreSQL and pass that same version to put(...)
 * so a concurrent write incrementing the version can never be overwritten with stale DB data.
 */
@Service
public class AvailabilityCacheService {

    private static final Logger log = LoggerFactory.getLogger(AvailabilityCacheService.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final Duration ttl;

    public AvailabilityCacheService(
            StringRedisTemplate redis,
            ObjectMapper objectMapper,
            @Value("${villagov.availability-cache-ttl-seconds:60}") long ttlSeconds) {
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.ttl = Duration.ofSeconds(ttlSeconds);
    }

    public Optional<AvailabilityResponse> get(UUID propertyId, String version, LocalDate from, LocalDate to) {
        try {
            String key = cacheKey(propertyId, version, from, to);
            String json = redis.opsForValue().get(key);
            if (json == null) {
                return Optional.empty();
            }
            AvailabilityResponse cached = objectMapper.readValue(json, AvailabilityResponse.class);
            return Optional.of(new AvailabilityResponse(
                    cached.propertyId(),
                    cached.from(),
                    cached.to(),
                    true,
                    cached.occupiedRanges(),
                    cached.availableDates()));
        } catch (Exception ex) {
            log.warn("Availability cache read failed, bypassing Redis: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    public void put(String version, AvailabilityResponse response) {
        try {
            String key = cacheKey(response.propertyId(), version, response.from(), response.to());
            redis.opsForValue().set(key, objectMapper.writeValueAsString(response), ttl);
        } catch (Exception ex) {
            log.warn("Availability cache write failed: {}", ex.getMessage());
        }
    }

    public void evictProperty(UUID propertyId) {
        try {
            redis.opsForValue().increment(versionKey(propertyId));
        } catch (Exception ex) {
            log.warn("Availability cache eviction failed for {}: {}", propertyId, ex.getMessage());
        }
    }

    public String currentVersion(UUID propertyId) {
        try {
            String ver = redis.opsForValue().get(versionKey(propertyId));
            return ver != null ? ver : "0";
        } catch (Exception ex) {
            log.warn("Availability cache version read failed for {}: {}", propertyId, ex.getMessage());
            return "0";
        }
    }

    private String versionKey(UUID propertyId) {
        return "villagov:avail:ver:" + propertyId;
    }

    private String cacheKey(UUID propertyId, String version, LocalDate from, LocalDate to) {
        return "villagov:avail:" + propertyId + ":v" + version + ":" + from + ":" + to;
    }
}
