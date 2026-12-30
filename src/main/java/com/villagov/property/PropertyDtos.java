package com.villagov.property;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class PropertyDtos {

    private PropertyDtos() {}

    public record CreatePropertyRequest(
            @NotBlank @Size(max = 32) String code,
            @NotBlank @Size(max = 120) String name,
            @NotBlank @Size(max = 64) String district,
            @Min(1) @Max(30) int maxGuests,
            @NotNull @DecimalMin("100.00") BigDecimal nightlyRateTry,
            @DecimalMin("0.05") @DecimalMax("1.00") BigDecimal depositRatio,
            @Size(max = 2000) String description,
            @Size(max = 500) String coverImageUrl,
            UUID businessId) {

        public CreatePropertyRequest(
                String code,
                String name,
                String district,
                int maxGuests,
                BigDecimal nightlyRateTry,
                BigDecimal depositRatio) {
            this(code, name, district, maxGuests, nightlyRateTry, depositRatio, null, null, null);
        }

        public CreatePropertyRequest(
                String code,
                String name,
                String district,
                int maxGuests,
                BigDecimal nightlyRateTry,
                BigDecimal depositRatio,
                String description,
                String coverImageUrl) {
            this(code, name, district, maxGuests, nightlyRateTry, depositRatio, description, coverImageUrl, null);
        }
    }

    public record UpdatePropertyRequest(
            @Size(min = 1, max = 120) String name,
            @Size(min = 1, max = 64) String district,
            @Min(1) @Max(30) Integer maxGuests,
            @DecimalMin("100.00") BigDecimal nightlyRateTry,
            @DecimalMin("0.05") @DecimalMax("1.00") BigDecimal depositRatio,
            Boolean active,
            @Size(max = 2000) String description,
            @Size(max = 500) String coverImageUrl,
            UUID businessId) {

        public UpdatePropertyRequest(
                String name,
                String district,
                Integer maxGuests,
                BigDecimal nightlyRateTry,
                BigDecimal depositRatio,
                Boolean active) {
            this(name, district, maxGuests, nightlyRateTry, depositRatio, active, null, null, null);
        }

        public UpdatePropertyRequest(
                String name,
                String district,
                Integer maxGuests,
                BigDecimal nightlyRateTry,
                BigDecimal depositRatio,
                Boolean active,
                String description,
                String coverImageUrl) {
            this(name, district, maxGuests, nightlyRateTry, depositRatio, active, description, coverImageUrl, null);
        }
    }

    public record PropertyResponse(
            UUID id,
            UUID businessId,
            String businessName,
            String code,
            String slug,
            String name,
            String district,
            int maxGuests,
            BigDecimal nightlyRateTry,
            BigDecimal depositRatio,
            boolean active,
            String description,
            String coverImageUrl,
            Instant createdAt) {}

    public record BookedRange(LocalDate checkIn, LocalDate checkOut, String status) {}

    public record AvailabilityResponse(
            UUID propertyId,
            LocalDate from,
            LocalDate to,
            boolean cached,
            List<BookedRange> occupiedRanges,
            List<LocalDate> availableDates) {}

    public record AvailablePropertyOption(
            UUID id,
            String code,
            String name,
            String district,
            UUID businessId,
            String businessName,
            int maxGuests,
            BigDecimal nightlyRateTry,
            BigDecimal suggestedTotalTry) {}

    public record AvailablePropertiesResponse(
            LocalDate checkIn,
            LocalDate checkOut,
            long nights,
            List<AvailablePropertyOption> properties) {}
}
