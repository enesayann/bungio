package com.villagov.payment;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public final class PaymentDtos {

    private PaymentDtos() {}

    public record PayReservationRequest(
            PaymentKind kind,
            @NotNull PaymentMethod method,
            @NotNull @DecimalMin("0.01") @Digits(integer = 10, fraction = 2) BigDecimal amountTry,
            @Size(max = 128) String bankReference) {

        public PayReservationRequest(PaymentMethod method, BigDecimal amountTry) {
            this(PaymentKind.PAYMENT, method, amountTry, null);
        }

        public PayReservationRequest(PaymentKind kind, PaymentMethod method, BigDecimal amountTry) {
            this(kind, method, amountTry, null);
        }
    }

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

    public record CancelPreviewResponse(
            UUID reservationId,
            long daysBeforeCheckIn,
            BigDecimal paidTry,
            BigDecimal suggestedRetainedTry,
            BigDecimal suggestedRefundTry) {}

    public record CancelReservationRequest(
            @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal refundAmountTry,
            @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal expectedPaidTry) {}

    public record ReversePaymentRequest(String reason) {}

    public record CancelReservationResponse(
            UUID reservationId,
            String reservationStatus,
            long daysBeforeCheckIn,
            BigDecimal refundAmountTry,
            BigDecimal retainedFeeTry,
            UUID refundIntentId,
            String refundStatus) {}
}
