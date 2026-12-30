package com.villagov.payment;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public final class PaymentDtos {

    private PaymentDtos() {}

    public record PayReservationRequest(
            @NotNull PaymentKind kind,
            @NotNull PaymentMethod method,
            @DecimalMin("0.01") BigDecimal amountTry) {}

    public record PaymentResponse(
            UUID paymentIntentId,
            UUID reservationId,
            PaymentKind kind,
            PaymentMethod method,
            BigDecimal amountTry,
            String providerTxId,
            PaymentStatus status,
            String reservationStatus,
            Instant settledAt,
            String message) {}

    public record CancelReservationResponse(
            UUID reservationId,
            String reservationStatus,
            long daysBeforeCheckIn,
            BigDecimal refundAmountTry,
            BigDecimal retainedFeeTry,
            UUID refundIntentId,
            String refundStatus) {}
}
