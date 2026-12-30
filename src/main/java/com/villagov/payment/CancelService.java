package com.villagov.payment;

import com.villagov.common.ApiException;
import com.villagov.idempotency.IdempotencyService;
import com.villagov.idempotency.IdempotencyService.AcquireResult;
import com.villagov.ledger.LedgerAccountCode;
import com.villagov.ledger.LedgerDtos.PostingLine;
import com.villagov.ledger.LedgerService;
import com.villagov.outbox.OutboxService;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class CancelService {

    private static final String SCOPE_CANCEL = "CANCEL_RESERVATION";

    private final ReservationRepository reservationRepo;
    private final PaymentIntentRepository intentRepo;
    private final LedgerService ledgerService;
    private final OutboxService outboxService;
    private final IdempotencyService idempotencyService;
    private final AvailabilityCacheService availabilityCache;
    private final TransactionTemplate txTemplate;
    private final Clock clock;
    private final ZoneId businessZoneId;

    public CancelService(
            ReservationRepository reservationRepo,
            PaymentIntentRepository intentRepo,
            LedgerService ledgerService,
            OutboxService outboxService,
            IdempotencyService idempotencyService,
            AvailabilityCacheService availabilityCache,
            TransactionTemplate txTemplate,
            Clock clock,
            ZoneId businessZoneId) {
        this.reservationRepo = reservationRepo;
        this.intentRepo = intentRepo;
        this.ledgerService = ledgerService;
        this.outboxService = outboxService;
        this.idempotencyService = idempotencyService;
        this.availabilityCache = availabilityCache;
        this.txTemplate = txTemplate;
        this.clock = clock;
        this.businessZoneId = businessZoneId;
    }

    public CancelReservationResponse cancel(UUID reservationId, String idempotencyKey) {
        String hash = idempotencyService.hashPayload(Map.of("reservationId", reservationId.toString()));
        AcquireResult acquired = idempotencyService.acquire(SCOPE_CANCEL, idempotencyKey, hash);
        if (acquired.replay()) {
            return idempotencyService.deserialize(
                    acquired.cachedResponse().responseBodyJson(), CancelReservationResponse.class);
        }

        try {
            CancelReservationResponse response = txTemplate.execute(status -> executeCancel(reservationId));
            idempotencyService.complete(SCOPE_CANCEL, idempotencyKey, HttpStatus.OK.value(), response);
            return response;
        } catch (RuntimeException ex) {
            idempotencyService.release(SCOPE_CANCEL, idempotencyKey);
            throw ex;
        }
    }

    private CancelReservationResponse executeCancel(UUID reservationId) {
        ReservationResponse res = reservationRepo.findByIdForUpdate(reservationId)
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

        Instant now = clock.instant();
        ReservationStatus priorStatus = res.status();
        reservationRepo.updateStatus(res.id(), priorStatus, ReservationStatus.CANCELLED, now);

        // Determine refund method from succeeded deposit payment
        PaymentMethod refundMethod = intentRepo.findByReservationId(res.id()).stream()
                .filter(p -> p.kind() == PaymentKind.DEPOSIT && p.status() == PaymentStatus.SUCCEEDED)
                .map(PaymentIntentRow::method)
                .findFirst()
                .orElse(PaymentMethod.IBAN);

        BigDecimal retainedFee = daysBefore >= 7
                ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                : res.depositAmountTry().multiply(new BigDecimal("0.50")).setScale(2, RoundingMode.HALF_UP);

        BigDecimal totalPaid = priorStatus == ReservationStatus.PAID_IN_FULL
                ? res.totalAmountTry()
                : res.depositAmountTry();
        BigDecimal refundAmount = totalPaid.subtract(retainedFee).setScale(2, RoundingMode.HALF_UP);

        // For CONFIRMED with <7 days penalty, immediately recognize the 50% forfeited deposit as revenue
        if (priorStatus == ReservationStatus.CONFIRMED && retainedFee.compareTo(BigDecimal.ZERO) > 0) {
            ledgerService.postEntry(
                    "CANCELLATION_FEE_RECOGNITION",
                    res.id(),
                    "50% deposit cancellation fee recognized for reservation " + res.id(),
                    List.of(
                            PostingLine.debit(LedgerAccountCode.DEPOSIT_LIABILITY, retainedFee),
                            PostingLine.credit(LedgerAccountCode.BOOKING_REVENUE, retainedFee)));
        }

        // Reverse agency commission accrual if reservation was PAID_IN_FULL on AGENCY channel
        if (priorStatus == ReservationStatus.PAID_IN_FULL
                && res.channel() == BookingChannel.AGENCY
                && res.agencyCommissionRatio().compareTo(BigDecimal.ZERO) > 0) {
            BigDecimal commission = res.totalAmountTry()
                    .multiply(res.agencyCommissionRatio())
                    .setScale(2, RoundingMode.HALF_UP);
            if (commission.compareTo(BigDecimal.ZERO) > 0) {
                ledgerService.postEntry(
                        "AGENCY_COMMISSION_REVERSAL",
                        res.id(),
                        "Agency commission reversed on cancellation of reservation " + res.id(),
                        List.of(
                                PostingLine.debit(LedgerAccountCode.AGENCY_PAYABLE, commission),
                                PostingLine.credit(LedgerAccountCode.AGENCY_COMMISSION, commission)));
            }
        }

        UUID refundIntentId = null;
        String refundStatus = "NONE";
        if (refundAmount.compareTo(BigDecimal.ZERO) > 0) {
            refundIntentId = UUID.randomUUID();
            if (!refundMethod.isBankChannel()) {
                // Cash refund settles immediately on CASH_ON_HAND
                intentRepo.insert(
                        refundIntentId,
                        res.id(),
                        PaymentKind.REFUND,
                        refundAmount,
                        PaymentMethod.CASH,
                        null,
                        PaymentStatus.SUCCEEDED,
                        now,
                        now);
                LedgerAccountCode sourceAccount = priorStatus == ReservationStatus.PAID_IN_FULL
                        ? LedgerAccountCode.BOOKING_REVENUE
                        : LedgerAccountCode.DEPOSIT_LIABILITY;
                ledgerService.postEntry(
                        "REFUND_SETTLEMENT",
                        refundIntentId,
                        "Cash refund settled for cancelled reservation " + res.id(),
                        List.of(
                                PostingLine.debit(sourceAccount, refundAmount),
                                PostingLine.credit(LedgerAccountCode.CASH_ON_HAND, refundAmount)));
                refundStatus = PaymentStatus.SUCCEEDED.name();
            } else {
                // Bank refund queued for PaymentAndRefundWorker
                intentRepo.insert(
                        refundIntentId,
                        res.id(),
                        PaymentKind.REFUND,
                        refundAmount,
                        refundMethod,
                        "VG-RF-" + refundIntentId,
                        PaymentStatus.PENDING,
                        null,
                        now);
                refundStatus = PaymentStatus.PENDING.name();
            }
        }

        outboxService.enqueue(
                "RESERVATION",
                res.id(),
                "RESERVATION_CANCELLED",
                Map.of(
                        "reservationId", res.id().toString(),
                        "daysBeforeCheckIn", daysBefore,
                        "refundAmountTry", refundAmount.toPlainString(),
                        "retainedFeeTry", retainedFee.toPlainString(),
                        "refundIntentId", refundIntentId != null ? refundIntentId.toString() : ""));

        availabilityCache.evictProperty(res.propertyId());

        return new CancelReservationResponse(
                res.id(),
                ReservationStatus.CANCELLED.name(),
                daysBefore,
                refundAmount,
                retainedFee,
                refundIntentId,
                refundStatus);
    }
}
