package com.villagov.payment;

import com.villagov.auth.TenantContext;
import com.villagov.common.ApiException;
import com.villagov.idempotency.IdempotencyService;
import com.villagov.idempotency.IdempotencyService.AcquireResult;
import com.villagov.ledger.LedgerAccountCode;
import com.villagov.ledger.LedgerDtos.PostingLine;
import com.villagov.ledger.LedgerService;
import com.villagov.outbox.OutboxService;
import com.villagov.payment.PaymentDtos.CancelPreviewResponse;
import com.villagov.payment.PaymentDtos.CancelReservationRequest;
import com.villagov.payment.PaymentDtos.CancelReservationResponse;
import com.villagov.payment.PaymentIntentRepository.PaymentIntentRow;
import com.villagov.property.AvailabilityCacheService;
import com.villagov.reservation.BookingChannel;
import com.villagov.reservation.ReservationDtos.ReservationResponse;
import com.villagov.reservation.ReservationRepository;
import com.villagov.reservation.ReservationStatus;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class CancelService {

    private static final String SCOPE_CANCEL = "CANCEL_RESERVATION";

    private record RefundLeg(PaymentMethod method, BigDecimal amountTry) {}

    private record CancellationSuggestion(
            long daysBefore, BigDecimal paidTry, BigDecimal suggestedRetainedTry, BigDecimal suggestedRefundTry) {}

    private record CancelOutcome(CancelReservationResponse response, UUID propertyId) {}

    private final ReservationRepository reservationRepo;
    private final PaymentIntentRepository intentRepo;
    private final LedgerService ledgerService;
    private final OutboxService outboxService;
    private final IdempotencyService idempotencyService;
    private final AvailabilityCacheService availabilityCache;
    private final TransactionTemplate txTemplate;
    private final Clock clock;
    private final ZoneId businessZoneId;
    private final boolean bankGatewayEnabled;

    public CancelService(
            ReservationRepository reservationRepo,
            PaymentIntentRepository intentRepo,
            LedgerService ledgerService,
            OutboxService outboxService,
            IdempotencyService idempotencyService,
            AvailabilityCacheService availabilityCache,
            TransactionTemplate txTemplate,
            Clock clock,
            ZoneId businessZoneId,
            @Value("${villagov.payment.bank-gateway-enabled:false}") boolean bankGatewayEnabled) {
        this.reservationRepo = reservationRepo;
        this.intentRepo = intentRepo;
        this.ledgerService = ledgerService;
        this.outboxService = outboxService;
        this.idempotencyService = idempotencyService;
        this.availabilityCache = availabilityCache;
        this.txTemplate = txTemplate;
        this.clock = clock;
        this.businessZoneId = businessZoneId;
        this.bankGatewayEnabled = bankGatewayEnabled;
    }

    public CancelPreviewResponse preview(UUID reservationId) {
        UUID tenantId = TenantContext.requireTenantId();
        ReservationResponse res = reservationRepo.findById(tenantId, reservationId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "RESERVATION_NOT_FOUND", "Reservation not found: " + reservationId));
        if (res.status() != ReservationStatus.CONFIRMED && res.status() != ReservationStatus.PAID_IN_FULL) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "CANCELLATION_NOT_ALLOWED",
                    "Only CONFIRMED or PAID_IN_FULL reservations can be cancelled, current: " + res.status());
        }
        LocalDate todayIstanbul = LocalDate.ofInstant(clock.instant(), businessZoneId);
        long daysBefore = ChronoUnit.DAYS.between(todayIstanbul, res.checkIn());
        if (daysBefore <= 0) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "CANCELLATION_AFTER_CHECKIN_NOT_ALLOWED",
                    "Cancellation is not allowed on or after check-in date (" + res.checkIn() + ").");
        }
        List<PaymentIntentRow> history = intentRepo.findByReservationId(tenantId, res.id());
        CancellationSuggestion suggestion = computeSuggestion(res, history, daysBefore);
        return new CancelPreviewResponse(
                res.id(),
                suggestion.daysBefore(),
                suggestion.paidTry(),
                suggestion.suggestedRetainedTry(),
                suggestion.suggestedRefundTry());
    }

    public CancelReservationResponse cancel(UUID reservationId, String idempotencyKey) {
        return cancel(reservationId, idempotencyKey, null);
    }

    public CancelReservationResponse cancel(
            UUID reservationId, String idempotencyKey, CancelReservationRequest request) {
        UUID tenantId = TenantContext.requireTenantId();
        BigDecimal requestedRefund = (request != null && request.refundAmountTry() != null)
                ? request.refundAmountTry().setScale(2, RoundingMode.HALF_UP)
                : null;
        BigDecimal expectedPaid = (request != null && request.expectedPaidTry() != null)
                ? request.expectedPaidTry().setScale(2, RoundingMode.HALF_UP)
                : null;

        String hash = idempotencyService.hashPayload(Map.of(
                "reservationId", reservationId.toString(),
                "refundAmountTry", requestedRefund != null ? requestedRefund.toPlainString() : "SUGGESTED",
                "expectedPaidTry", expectedPaid != null ? expectedPaid.toPlainString() : "ANY"));
        AcquireResult acquired = idempotencyService.acquire(SCOPE_CANCEL, idempotencyKey, hash);
        if (acquired.replay()) {
            return idempotencyService.deserialize(
                    acquired.cachedResponse().responseBodyJson(), CancelReservationResponse.class);
        }

        try {
            CancelOutcome result = txTemplate.execute(status -> {
                CancelOutcome r = executeCancel(tenantId, reservationId, requestedRefund, expectedPaid);
                idempotencyService.completeInCurrentTx(
                        SCOPE_CANCEL, idempotencyKey, HttpStatus.OK.value(), r.response());
                return r;
            });
            availabilityCache.evictProperty(result.propertyId());
            return result.response();
        } catch (RuntimeException ex) {
            idempotencyService.release(SCOPE_CANCEL, idempotencyKey);
            throw ex;
        }
    }

    private CancelOutcome executeCancel(
            UUID tenantId, UUID reservationId, BigDecimal requestedRefund, BigDecimal expectedPaid) {
        ReservationResponse res = reservationRepo.findByIdForUpdate(tenantId, reservationId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "RESERVATION_NOT_FOUND", "Reservation not found: " + reservationId));

        if (res.status() != ReservationStatus.CONFIRMED && res.status() != ReservationStatus.PAID_IN_FULL) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "CANCELLATION_NOT_ALLOWED",
                    "Only CONFIRMED or PAID_IN_FULL reservations can be cancelled, current: " + res.status());
        }

        if (intentRepo.hasActivePendingOrUnknownIntent(res.id())) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "PAYMENT_IN_FLIGHT",
                    "Cannot cancel while a payment or refund is PENDING or UNKNOWN; wait for bank resolution.");
        }

        LocalDate todayIstanbul = LocalDate.ofInstant(clock.instant(), businessZoneId);
        long daysBefore = ChronoUnit.DAYS.between(todayIstanbul, res.checkIn());
        if (daysBefore <= 0) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "CANCELLATION_AFTER_CHECKIN_NOT_ALLOWED",
                    "Cancellation is not allowed on or after check-in date (" + res.checkIn() + ").");
        }

        List<PaymentIntentRow> history = intentRepo.findByReservationId(tenantId, res.id());
        CancellationSuggestion suggestion = computeSuggestion(res, history, daysBefore);
        BigDecimal totalPaid = suggestion.paidTry();

        if (expectedPaid != null && expectedPaid.compareTo(totalPaid) != 0) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "PAID_AMOUNT_CHANGED",
                    "Paid amount changed from " + expectedPaid.toPlainString()
                            + " to " + totalPaid.toPlainString() + ". Please review the updated refund amount.");
        }

        BigDecimal refundAmount;
        if (requestedRefund != null) {
            if (requestedRefund.compareTo(BigDecimal.ZERO) < 0 || requestedRefund.compareTo(totalPaid) > 0) {
                throw new ApiException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        "INVALID_REFUND_AMOUNT",
                        "Refund amount (" + requestedRefund.toPlainString()
                                + ") must be between 0.00 and paid amount (" + totalPaid.toPlainString() + ").");
            }
            refundAmount = requestedRefund;
        } else {
            refundAmount = suggestion.suggestedRefundTry();
        }
        BigDecimal retainedFee = totalPaid.subtract(refundAmount).setScale(2, RoundingMode.HALF_UP);

        Instant now = clock.instant();
        ReservationStatus priorStatus = res.status();
        int updated = reservationRepo.updateStatus(tenantId, res.id(), priorStatus, ReservationStatus.CANCELLED, now);
        if (updated != 1) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "RESERVATION_STATE_CHANGED",
                    "Reservation state changed concurrently during cancellation.");
        }

        boolean revenueRecognized = priorStatus == ReservationStatus.PAID_IN_FULL
                || ledgerService.hasRevenueRecognized(tenantId, res.id());

        if (!revenueRecognized && retainedFee.compareTo(BigDecimal.ZERO) > 0) {
            ledgerService.postEntry(
                    tenantId,
                    "CANCELLATION_FEE_RECOGNITION",
                    res.id(),
                    "Cancellation fee recognized for reservation " + res.id(),
                    List.of(
                            PostingLine.debit(LedgerAccountCode.DEPOSIT_LIABILITY, retainedFee),
                            PostingLine.credit(LedgerAccountCode.BOOKING_REVENUE, retainedFee)));
        }

        if (priorStatus == ReservationStatus.PAID_IN_FULL
                && res.channel() == BookingChannel.AGENCY
                && res.agencyCommissionRatio().compareTo(BigDecimal.ZERO) > 0) {
            BigDecimal commission = res.totalAmountTry()
                    .multiply(res.agencyCommissionRatio())
                    .setScale(2, RoundingMode.HALF_UP);
            if (commission.compareTo(BigDecimal.ZERO) > 0) {
                ledgerService.postEntry(
                        tenantId,
                        "AGENCY_COMMISSION_REVERSAL",
                        res.id(),
                        "Agency commission reversed on cancellation of reservation " + res.id(),
                        List.of(
                                PostingLine.debit(LedgerAccountCode.AGENCY_PAYABLE, commission),
                                PostingLine.credit(LedgerAccountCode.AGENCY_COMMISSION, commission)));
            }
        }

        List<RefundLeg> legs = buildRefundLegsLifo(history, refundAmount);

        LedgerAccountCode sourceAccount = revenueRecognized
                ? LedgerAccountCode.BOOKING_REVENUE
                : LedgerAccountCode.DEPOSIT_LIABILITY;

        UUID primaryRefundIntentId = null;
        boolean hasPendingBankRefund = false;
        boolean hasAnyRefund = false;

        for (RefundLeg leg : legs) {
            hasAnyRefund = true;
            UUID legIntentId = UUID.randomUUID();
            if (!bankGatewayEnabled || !leg.method().isBankChannel()) {
                intentRepo.insert(
                        legIntentId,
                        tenantId,
                        res.id(),
                        PaymentKind.REFUND,
                        leg.amountTry(),
                        leg.method(),
                        null,
                        PaymentStatus.SUCCEEDED,
                        now,
                        now);
                LedgerAccountCode assetAccount = leg.method().isBankChannel()
                        ? LedgerAccountCode.BANK_CLEARING
                        : LedgerAccountCode.CASH_ON_HAND;
                ledgerService.postEntry(
                        tenantId,
                        "REFUND_SETTLEMENT",
                        legIntentId,
                        leg.method().isBankChannel()
                                ? "Manual refund recorded for cancelled reservation " + res.id()
                                : "Cash refund settled for cancelled reservation " + res.id(),
                        List.of(
                                PostingLine.debit(sourceAccount, leg.amountTry()),
                                PostingLine.credit(assetAccount, leg.amountTry())));
                if (primaryRefundIntentId == null) {
                    primaryRefundIntentId = legIntentId;
                }
            } else {
                intentRepo.insert(
                        legIntentId,
                        tenantId,
                        res.id(),
                        PaymentKind.REFUND,
                        leg.amountTry(),
                        leg.method(),
                        "VG-RF-" + legIntentId,
                        PaymentStatus.PENDING,
                        null,
                        now);
                hasPendingBankRefund = true;
                primaryRefundIntentId = legIntentId;
            }
        }

        String refundStatus = !hasAnyRefund
                ? "NONE"
                : (hasPendingBankRefund ? PaymentStatus.PENDING.name() : PaymentStatus.SUCCEEDED.name());

        outboxService.enqueueForTenant(
                tenantId,
                "RESERVATION",
                res.id(),
                "RESERVATION_CANCELLED",
                Map.of(
                        "reservationId", res.id().toString(),
                        "daysBeforeCheckIn", daysBefore,
                        "refundAmountTry", refundAmount.toPlainString(),
                        "retainedFeeTry", retainedFee.toPlainString(),
                        "refundIntentId", primaryRefundIntentId != null ? primaryRefundIntentId.toString() : ""));

        return new CancelOutcome(
                new CancelReservationResponse(
                        res.id(),
                        ReservationStatus.CANCELLED.name(),
                        daysBefore,
                        refundAmount,
                        retainedFee,
                        primaryRefundIntentId,
                        refundStatus),
                res.propertyId());
    }

    private CancellationSuggestion computeSuggestion(
            ReservationResponse res, List<PaymentIntentRow> history, long daysBefore) {
        java.util.Set<UUID> reversedIds = history.stream()
                .filter(p -> p.kind() == PaymentKind.REVERSAL
                        && p.status() == PaymentStatus.SUCCEEDED
                        && p.reversedIntentId() != null)
                .map(PaymentIntentRow::reversedIntentId)
                .collect(java.util.stream.Collectors.toSet());

        List<PaymentIntentRow> settledPayments = history.stream()
                .filter(p -> p.kind() != PaymentKind.REFUND
                        && p.kind() != PaymentKind.REVERSAL
                        && p.status() == PaymentStatus.SUCCEEDED
                        && !reversedIds.contains(p.id()))
                .sorted(Comparator
                        .comparing(PaymentIntentRow::settledAt, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(PaymentIntentRow::createdAt))
                .toList();

        BigDecimal totalPaid = settledPayments.stream()
                .map(PaymentIntentRow::amountTry)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);

        BigDecimal retained;
        if (daysBefore >= 7 || settledPayments.isEmpty()) {
            retained = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        } else {
            BigDecimal firstPayment = settledPayments.get(0).amountTry().setScale(2, RoundingMode.HALF_UP);
            BigDecimal ratioCap = res.totalAmountTry()
                    .multiply(res.cancelDepositRatio())
                    .setScale(2, RoundingMode.HALF_UP);
            retained = firstPayment.min(ratioCap)
                    .multiply(new BigDecimal("0.50"))
                    .setScale(2, RoundingMode.HALF_UP);
        }

        BigDecimal refund = totalPaid.subtract(retained).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
        return new CancellationSuggestion(daysBefore, totalPaid, retained, refund);
    }

    private List<RefundLeg> buildRefundLegsLifo(List<PaymentIntentRow> history, BigDecimal totalRefundAmount) {
        if (totalRefundAmount.compareTo(BigDecimal.ZERO) <= 0) {
            return List.of();
        }
        java.util.Set<UUID> reversedIds = history.stream()
                .filter(p -> p.kind() == PaymentKind.REVERSAL
                        && p.status() == PaymentStatus.SUCCEEDED
                        && p.reversedIntentId() != null)
                .map(PaymentIntentRow::reversedIntentId)
                .collect(java.util.stream.Collectors.toSet());

        List<PaymentIntentRow> lifoPayments = history.stream()
                .filter(p -> p.kind() != PaymentKind.REFUND
                        && p.kind() != PaymentKind.REVERSAL
                        && p.status() == PaymentStatus.SUCCEEDED
                        && !reversedIds.contains(p.id()))
                .sorted(Comparator
                        .comparing(PaymentIntentRow::settledAt, Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(PaymentIntentRow::createdAt, Comparator.reverseOrder()))
                .toList();

        BigDecimal remaining = totalRefundAmount.setScale(2, RoundingMode.HALF_UP);
        Map<PaymentMethod, BigDecimal> mergedByMethod = new LinkedHashMap<>();

        for (PaymentIntentRow payment : lifoPayments) {
            if (remaining.compareTo(BigDecimal.ZERO) <= 0) {
                break;
            }
            BigDecimal allocate = remaining.min(payment.amountTry().setScale(2, RoundingMode.HALF_UP));
            if (allocate.compareTo(BigDecimal.ZERO) > 0) {
                mergedByMethod.merge(payment.method(), allocate, BigDecimal::add);
                remaining = remaining.subtract(allocate).setScale(2, RoundingMode.HALF_UP);
            }
        }

        return mergedByMethod.entrySet().stream()
                .map(e -> new RefundLeg(e.getKey(), e.getValue().setScale(2, RoundingMode.HALF_UP)))
                .toList();
    }
}
