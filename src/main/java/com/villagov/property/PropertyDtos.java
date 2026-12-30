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
            @DecimalMin("0.05") @DecimalMax("1.00") BigDecimal depositRatio) {}

    public record UpdatePropertyRequest(
            @Size(min = 1, max = 120) String name,
            @Size(min = 1, max = 64) String district,
            @Min(1) @Max(30) Integer maxGuests,
            @DecimalMin("100.00") BigDecimal nightlyRateTry,
            @DecimalMin("0.05") @DecimalMax("1.00") BigDecimal depositRatio,
            Boolean active) {}

    public record PropertyResponse(
            UUID id,
            String code,
            String name,
            String district,
            int maxGuests,
            BigDecimal nightlyRateTry,
            BigDecimal depositRatio,
            boolean active,
            Instant createdAt) {}

    public record BookedRange(LocalDate checkIn, LocalDate checkOut, String status) {}

    public record AvailabilityResponse(
            UUID propertyId,
            LocalDate from,
            LocalDate to,
            boolean cached,
            List<BookedRange> occupiedRanges,
            List<LocalDate> availableDates) {}
}
