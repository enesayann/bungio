package com.villagov.reservation;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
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

public final class ReservationDtos {

    private ReservationDtos() {}

    public record CreateHoldRequest(
            @NotNull UUID propertyId,
            @NotBlank @Size(max = 120) String guestName,
            @NotBlank @Size(max = 32) String guestPhone,
            @NotNull BookingChannel channel,
            @NotNull LocalDate checkIn,
            @NotNull LocalDate checkOut,
            @DecimalMin("0.00") @DecimalMax("0.50") BigDecimal agencyCommissionRatio,
            @Size(max = 500) String notes,
            @DecimalMin("1.00") @Digits(integer = 10, fraction = 2) BigDecimal totalAmountTry) {

        public CreateHoldRequest(
                UUID propertyId,
                String guestName,
                String guestPhone,
                BookingChannel channel,
                LocalDate checkIn,
                LocalDate checkOut,
                BigDecimal agencyCommissionRatio) {
            this(propertyId, guestName, guestPhone, channel, checkIn, checkOut, agencyCommissionRatio, null, null);
        }

        public CreateHoldRequest(
                UUID propertyId,
                String guestName,
                String guestPhone,
                BookingChannel channel,
                LocalDate checkIn,
                LocalDate checkOut,
                BigDecimal agencyCommissionRatio,
                String notes) {
            this(propertyId, guestName, guestPhone, channel, checkIn, checkOut, agencyCommissionRatio, notes, null);
        }
    }

    public record UpdateReservationNotesRequest(@Size(max = 500) String notes) {}

    public record UpdateReservationTotalRequest(
            @NotNull @DecimalMin("1.00") @Digits(integer = 10, fraction = 2) BigDecimal totalAmountTry) {}

    public record ReservationResponse(
            UUID id,
            UUID propertyId,
            String publicToken,
            String guestName,
            String guestPhone,
            BookingChannel channel,
            BigDecimal agencyCommissionRatio,
            LocalDate checkIn,
            LocalDate checkOut,
            ReservationStatus status,
            BigDecimal totalAmountTry,
            BigDecimal paidAmountTry,
            BigDecimal remainingAmountTry,
            BigDecimal cancelDepositRatio,
            String notes,
            Instant holdExpiresAt,
            Instant createdAt,
            Instant updatedAt) {}

    public record PaymentIntentSummary(
            UUID id,
            String kind,
            BigDecimal amountTry,
            String method,
            String providerTxId,
            String status,
            Instant settledAt,
            String failureReason,
            UUID reversedIntentId) {

        public PaymentIntentSummary(
                UUID id,
                String kind,
                BigDecimal amountTry,
                String method,
                String providerTxId,
                String status,
                Instant settledAt,
                String failureReason) {
            this(id, kind, amountTry, method, providerTxId, status, settledAt, failureReason, null);
        }
    }

    public record ReservationDetailResponse(
            ReservationResponse reservation,
            List<PaymentIntentSummary> payments) {}

    public record MoveTargetOption(
            UUID propertyId,
            String code,
            String name,
            String district,
            int maxGuests,
            boolean lowerCapacity,
            boolean differentOwner) {}

    public record MoveOptionsResponse(
            UUID reservationId,
            UUID currentPropertyId,
            String currentPropertyName,
            int currentMaxGuests,
            UUID businessId,
            LocalDate checkIn,
            LocalDate checkOut,
            List<MoveTargetOption> options) {}

    public record MoveReservationRequest(@NotNull UUID targetPropertyId) {}

    public record ExtendHoldRequest(@Min(15) @Max(720) Integer extendMinutes) {}

    public record RescheduleReservationRequest(
            @NotNull LocalDate checkIn,
            @NotNull LocalDate checkOut,
            @DecimalMin("1.00") @Digits(integer = 10, fraction = 2) BigDecimal newTotalAmountTry) {}
}
