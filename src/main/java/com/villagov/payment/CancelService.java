package com.villagov.payment;

import com.villagov.auth.TenantContext;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class CancelService {

    private static final String SCOPE_CANCEL = "CANCEL_RESERVATION";

    private record RefundLeg(PaymentMethod method, BigDecimal amountTry) {}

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
        UUID tenantId = TenantContext.requireTenantId();
        String hash = idempotencyService.hashPayload(Map.of("reservationId", reservationId.toString()));
        AcquireResult acquired = idempotencyService.acquire(SCOPE_CANCEL, idempotencyKey, hash);
        if (acquired.replay()) {
            return idempotencyService.deserialize(
                    acquired.cachedResponse().responseBodyJson(), CancelReservationResponse.class);
        }

        try {
            CancelOutcome result = txTemplate.execute(status -> {
                CancelOutcome r = executeCancel(tenantId, reservationId);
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

    private record CancelOutcome(CancelReservationResponse response, UUID propertyId) {}

    private CancelOutcome executeCancel(UUID tenantId, UUID reservationId) {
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

        Instant now = clock.instant();
        ReservationStatus priorStatus = res.status();
        int updated = reservationRepo.updateStatus(tenantId, res.id(), priorStatus, ReservationStatus.CANCELLED, now);
        if (updated != 1) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "RESERVATION_STATE_CHANGED",
                    "Reservation state changed concurrently during cancellation.");
        }

        List<PaymentIntentRow> history = intentRepo.findByReservationId(tenantId, res.id());
        PaymentMethod depositMethod = history.stream()
                .filter(p -> p.kind() == PaymentKind.DEPOSIT && p.status() == PaymentStatus.SUCCEEDED)
                .map(PaymentIntentRow::method)
                .findFirst()
                .orElse(PaymentMethod.IBAN);
        PaymentMethod remainderMethod = history.stream()
                .filter(p -> p.kind() == PaymentKind.REMAINDER && p.status() == PaymentStatus.SUCCEEDED)
                .map(PaymentIntentRow::method)
                .findFirst()
                .orElse(depositMethod);

        BigDecimal retainedFee = daysBefore >= 7
                ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                : res.depositAmountTry().multiply(new BigDecimal("0.50")).setScale(2, RoundingMode.HALF_UP);

        BigDecimal totalPaid = priorStatus == ReservationStatus.PAID_IN_FULL
                ? res.totalAmountTry()
                : res.depositAmountTry();
        BigDecimal refundAmount = totalPaid.subtract(retainedFee).setScale(2, RoundingMode.HALF_UP);

        if (priorStatus == ReservationStatus.CONFIRMED && retainedFee.compareTo(BigDecimal.ZERO) > 0) {
            ledgerService.postEntry(
                    tenantId,
                    "CANCELLATION_FEE_RECOGNITION",
                    res.id(),
                    "50% deposit cancellation fee recognized for reservation " + res.id(),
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

        List<RefundLeg> legs = buildRefundLegs(res, priorStatus, depositMethod, remainderMethod, retainedFee, refundAmount);

        LedgerAccountCode sourceAccount = priorStatus == ReservationStatus.PAID_IN_FULL
                ? LedgerAccountCode.BOOKING_REVENUE
                : LedgerAccountCode.DEPOSIT_LIABILITY;

        UUID primaryRefundIntentId = null;
        boolean hasPendingBankRefund = false;
        boolean hasAnyRefund = false;

        for (RefundLeg leg : legs) {
            hasAnyRefund = true;
            UUID legIntentId = UUID.randomUUID();
            if (!leg.method().isBankChannel()) {
                intentRepo.insert(
                        legIntentId,
                        tenantId,
                        res.id(),
                        PaymentKind.REFUND,
                        leg.amountTry(),
                        PaymentMethod.CASH,
                        null,
                        PaymentStatus.SUCCEEDED,
                        now,
                        now);
                ledgerService.postEntry(
                        tenantId,
                        "REFUND_SETTLEMENT",
                        legIntentId,
                        "Cash refund settled for cancelled reservation " + res.id(),
                        List.of(
                                PostingLine.debit(sourceAccount, leg.amountTry()),
                                PostingLine.credit(LedgerAccountCode.CASH_ON_HAND, leg.amountTry())));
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

    private List<RefundLeg> buildRefundLegs(
            ReservationResponse res,
            ReservationStatus priorStatus,
            PaymentMethod depositMethod,
            PaymentMethod remainderMethod,
            BigDecimal retainedFee,
            BigDecimal totalRefundAmount) {
        if (totalRefundAmount.compareTo(BigDecimal.ZERO) <= 0) {
            return List.of();
        }
        if (priorStatus != ReservationStatus.PAID_IN_FULL || depositMethod == remainderMethod) {
            return List.of(new RefundLeg(depositMethod, totalRefundAmount));
        }

        List<RefundLeg> legs = new ArrayList<>(2);
        BigDecimal remainderPaid = res.totalAmountTry()
                .subtract(res.depositAmountTry())
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal depositRefund = res.depositAmountTry()
                .subtract(retainedFee)
                .setScale(2, RoundingMode.HALF_UP);

        if (depositRefund.compareTo(BigDecimal.ZERO) > 0) {
            legs.add(new RefundLeg(depositMethod, depositRefund));
        }
        if (remainderPaid.compareTo(BigDecimal.ZERO) > 0) {
            legs.add(new RefundLeg(remainderMethod, remainderPaid));
        }
        return legs;
    }
}
