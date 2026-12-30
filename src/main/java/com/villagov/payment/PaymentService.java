package com.villagov.payment;

import com.villagov.auth.TenantContext;
import com.villagov.common.ApiException;
import com.villagov.idempotency.IdempotencyService;
import com.villagov.idempotency.IdempotencyService.AcquireResult;
import com.villagov.ledger.LedgerAccountCode;
import com.villagov.ledger.LedgerDtos.PostingLine;
import com.villagov.ledger.LedgerService;
import com.villagov.outbox.OutboxService;
import com.villagov.payment.MockBankGateway.GatewayOutcome;
import com.villagov.payment.PaymentDtos.PayReservationRequest;
import com.villagov.payment.PaymentDtos.PaymentResponse;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PaymentService {

    private static final String SCOPE_PAY = "PAY_RESERVATION";

    private final ReservationRepository reservationRepo;
    private final PaymentIntentRepository intentRepo;
    private final LedgerService ledgerService;
    private final OutboxService outboxService;
    private final IdempotencyService idempotencyService;
    private final MockBankGateway mockBankGateway;
    private final AvailabilityCacheService availabilityCache;
    private final TransactionTemplate txTemplate;
    private final Clock clock;

    public PaymentService(
            ReservationRepository reservationRepo,
            PaymentIntentRepository intentRepo,
            LedgerService ledgerService,
            OutboxService outboxService,
            IdempotencyService idempotencyService,
            MockBankGateway mockBankGateway,
            AvailabilityCacheService availabilityCache,
            TransactionTemplate txTemplate,
            Clock clock) {
        this.reservationRepo = reservationRepo;
        this.intentRepo = intentRepo;
        this.ledgerService = ledgerService;
        this.outboxService = outboxService;
        this.idempotencyService = idempotencyService;
        this.mockBankGateway = mockBankGateway;
        this.availabilityCache = availabilityCache;
        this.txTemplate = txTemplate;
        this.clock = clock;
    }

    public record PaymentOutcome(int httpStatus, PaymentResponse body) {}

    private record PendingSetup(
            PaymentIntentRow intent, UUID propertyId, ReservationResponse reservation) {}

    public PaymentOutcome pay(
            UUID reservationId,
            String idempotencyKey,
            PayReservationRequest req,
            MockBankMode mockBankMode) {
        UUID tenantId = TenantContext.requireTenantId();
        if (req.kind() == PaymentKind.REFUND) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_PAYMENT_KIND",
                    "Use POST /api/v1/reservations/{id}/cancel to initiate refunds.");
        }

        String hash = idempotencyService.hashPayload(Map.of(
                "reservationId", reservationId.toString(),
                "kind", req.kind().name(),
                "method", req.method().name(),
                "amountTry", req.amountTry() != null ? req.amountTry().toPlainString() : "AUTO"));

        AcquireResult acquired = idempotencyService.acquire(SCOPE_PAY, idempotencyKey, hash);
        if (acquired.replay()) {
            PaymentResponse cached = idempotencyService.deserialize(
                    acquired.cachedResponse().responseBodyJson(), PaymentResponse.class);
            return new PaymentOutcome(acquired.cachedResponse().httpStatus(), cached);
        }

        try {
            if (!req.method().isBankChannel()) {
                PaymentResponse response = txTemplate.execute(status -> {
                    PaymentResponse resp = processCashPayment(tenantId, reservationId, req);
                    idempotencyService.completeInCurrentTx(SCOPE_PAY, idempotencyKey, HttpStatus.OK.value(), resp);
                    return resp;
                });
                reservationRepo.findById(tenantId, reservationId)
                        .ifPresent(r -> availabilityCache.evictProperty(r.propertyId()));
                return new PaymentOutcome(HttpStatus.OK.value(), response);
            }

            PendingSetup setup = txTemplate.execute(status -> createPendingBankIntent(tenantId, reservationId, req));

            GatewayOutcome gatewayOutcome = mockBankGateway.charge(
                    setup.intent().providerTxId(), setup.intent().amountTry(), mockBankMode);

            return switch (gatewayOutcome) {
                case SUCCEEDED -> {
                    PaymentResponse resp = txTemplate.execute(status -> {
                        PaymentResponse settled = finalizeSuccessfulBankPayment(setup.intent().id());
                        idempotencyService.completeInCurrentTx(
                                SCOPE_PAY, idempotencyKey, HttpStatus.OK.value(), settled);
                        return settled;
                    });
                    availabilityCache.evictProperty(setup.propertyId());
                    yield new PaymentOutcome(HttpStatus.OK.value(), resp);
                }
                case TIMEOUT -> {
                    PaymentResponse resp = txTemplate.execute(status -> {
                        PaymentResponse unknown = markBankPaymentUnknown(setup.intent().id());
                        idempotencyService.completeInCurrentTx(
                                SCOPE_PAY, idempotencyKey, HttpStatus.ACCEPTED.value(), unknown);
                        return unknown;
                    });
                    yield new PaymentOutcome(HttpStatus.ACCEPTED.value(), resp);
                }
                case DECLINED -> {
                    txTemplate.executeWithoutResult(status -> intentRepo.transitionStatus(
                            setup.intent().id(),
                            PaymentStatus.PENDING,
                            PaymentStatus.FAILED,
                            null,
                            "Mock bank declined payment",
                            clock.instant()));
                    idempotencyService.release(SCOPE_PAY, idempotencyKey);
                    throw new ApiException(
                            HttpStatus.UNPROCESSABLE_ENTITY,
                            "PAYMENT_DECLINED",
                            "Payment was declined by bank gateway.");
                }
            };
        } catch (RuntimeException ex) {
            idempotencyService.release(SCOPE_PAY, idempotencyKey);
            throw ex;
        }
    }

    private PaymentResponse processCashPayment(UUID tenantId, UUID reservationId, PayReservationRequest req) {
        ReservationResponse res = reservationRepo.findByIdForUpdate(tenantId, reservationId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "RESERVATION_NOT_FOUND", "Reservation not found: " + reservationId));
        Instant now = clock.instant();
        BigDecimal expectedAmount = validateAndResolveAmount(res, req, now);
        ensureNoActiveIntentOfKind(reservationId, req.kind());

        UUID intentId = UUID.randomUUID();
        PaymentIntentRow intent = intentRepo.insert(
                intentId,
                tenantId,
                reservationId,
                req.kind(),
                expectedAmount,
                PaymentMethod.CASH,
                null,
                PaymentStatus.SUCCEEDED,
                now,
                now);

        ReservationStatus nextStatus = applyReservationAndLedgerOnSuccess(tenantId, res, intent, now);
        return new PaymentResponse(
                intent.id(),
                reservationId,
                intent.kind(),
                intent.method(),
                intent.amountTry(),
                null,
                PaymentStatus.SUCCEEDED,
                nextStatus.name(),
                now,
                "Cash payment settled to CASH_ON_HAND.");
    }

    private PendingSetup createPendingBankIntent(UUID tenantId, UUID reservationId, PayReservationRequest req) {
        ReservationResponse res = reservationRepo.findByIdForUpdate(tenantId, reservationId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "RESERVATION_NOT_FOUND", "Reservation not found: " + reservationId));
        Instant now = clock.instant();
        BigDecimal expectedAmount = validateAndResolveAmount(res, req, now);
        ensureNoActiveIntentOfKind(reservationId, req.kind());

        UUID intentId = UUID.randomUUID();
        String providerTxId = "VG-" + intentId;
        PaymentIntentRow intent = intentRepo.insert(
                intentId,
                tenantId,
                reservationId,
                req.kind(),
                expectedAmount,
                req.method(),
                providerTxId,
                PaymentStatus.PENDING,
                null,
                now);
        return new PendingSetup(intent, res.propertyId(), res);
    }

    private void ensureNoActiveIntentOfKind(UUID reservationId, PaymentKind kind) {
        if (intentRepo.hasActiveIntentOfKind(reservationId, kind)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "PAYMENT_ALREADY_ACTIVE",
                    "An active or settled " + kind + " payment already exists for reservation " + reservationId);
        }
    }

    private BigDecimal validateAndResolveAmount(
            ReservationResponse res, PayReservationRequest req, Instant now) {
        if (req.kind() == PaymentKind.DEPOSIT) {
            if (res.status() != ReservationStatus.HOLD) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "INVALID_RESERVATION_STATE",
                        "Deposit requires reservation in HOLD status, current: " + res.status());
            }
            if (res.holdExpiresAt() != null && !res.holdExpiresAt().isAfter(now)) {
                throw new ApiException(
                        HttpStatus.CONFLICT, "HOLD_EXPIRED", "Reservation hold has already expired.");
            }
            BigDecimal expected = res.depositAmountTry().setScale(2, RoundingMode.HALF_UP);
            if (req.amountTry() != null && req.amountTry().setScale(2, RoundingMode.HALF_UP).compareTo(expected) != 0) {
                throw new ApiException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        "INVALID_AMOUNT",
                        "Deposit amount must equal " + expected.toPlainString());
            }
            return expected;
        }

        if (res.status() != ReservationStatus.CONFIRMED) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "INVALID_RESERVATION_STATE",
                    "Remainder payment requires CONFIRMED status, current: " + res.status());
        }
        BigDecimal expected = res.totalAmountTry()
                .subtract(res.depositAmountTry())
                .setScale(2, RoundingMode.HALF_UP);
        if (expected.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "NO_REMAINDER_DUE", "No remaining balance due on this reservation.");
        }
        if (req.amountTry() != null && req.amountTry().setScale(2, RoundingMode.HALF_UP).compareTo(expected) != 0) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_AMOUNT",
                    "Remainder amount must equal " + expected.toPlainString());
        }
        return expected;
    }

    public PaymentResponse finalizeSuccessfulBankPayment(UUID intentId) {
        PaymentIntentRow intent = intentRepo.findByIdForUpdate(intentId)
                .orElseThrow(() -> new IllegalStateException("PaymentIntent not found: " + intentId));
        UUID tenantId = intent.tenantId();
        ReservationResponse res = reservationRepo.findByIdForUpdate(tenantId, intent.reservationId())
                .orElseThrow(() -> new IllegalStateException("Reservation not found: " + intent.reservationId()));
        Instant now = clock.instant();

        if (intent.status() == PaymentStatus.SUCCEEDED) {
            return new PaymentResponse(
                    intent.id(),
                    res.id(),
                    intent.kind(),
                    intent.method(),
                    intent.amountTry(),
                    intent.providerTxId(),
                    PaymentStatus.SUCCEEDED,
                    res.status().name(),
                    intent.settledAt(),
                    "Payment already settled.");
        }

        int transitioned = intentRepo.transitionStatus(
                intent.id(), intent.status(), PaymentStatus.SUCCEEDED, now, null, now);
        if (transitioned != 1) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "PAYMENT_STATE_CHANGED",
                    "Payment intent status changed concurrently: " + intent.id());
        }

        if ((intent.kind() == PaymentKind.DEPOSIT || intent.kind() == PaymentKind.REMAINDER)
                && (res.status() == ReservationStatus.EXPIRED || res.status() == ReservationStatus.CANCELLED)) {
            ledgerService.postEntry(
                    tenantId,
                    "LATE_DEPOSIT_RECEIPT",
                    intent.id(),
                    "Late bank debit received for " + res.status() + " reservation " + res.id(),
                    List.of(
                            PostingLine.debit(LedgerAccountCode.BANK_CLEARING, intent.amountTry()),
                            PostingLine.credit(LedgerAccountCode.DEPOSIT_LIABILITY, intent.amountTry())));
            UUID refundId = UUID.randomUUID();
            intentRepo.insert(
                    refundId,
                    tenantId,
                    res.id(),
                    PaymentKind.REFUND,
                    intent.amountTry(),
                    intent.method(),
                    "VG-RF-" + refundId,
                    PaymentStatus.PENDING,
                    null,
                    now);
            outboxService.enqueueForTenant(
                    tenantId,
                    "RESERVATION",
                    res.id(),
                    "LATE_PAYMENT_REFUND_QUEUED",
                    Map.of(
                            "reservationId", res.id().toString(),
                            "originalIntentId", intent.id().toString(),
                            "refundIntentId", refundId.toString(),
                            "amountTry", intent.amountTry().toPlainString()));
            return new PaymentResponse(
                    intent.id(),
                    res.id(),
                    intent.kind(),
                    intent.method(),
                    intent.amountTry(),
                    intent.providerTxId(),
                    PaymentStatus.SUCCEEDED,
                    res.status().name(),
                    now,
                    "Late debit recorded in ledger; automatic refund queued.");
        }

        ReservationStatus nextStatus = applyReservationAndLedgerOnSuccess(tenantId, res, intent, now);
        return new PaymentResponse(
                intent.id(),
                res.id(),
                intent.kind(),
                intent.method(),
                intent.amountTry(),
                intent.providerTxId(),
                PaymentStatus.SUCCEEDED,
                nextStatus.name(),
                now,
                "Payment settled.");
    }

    private ReservationStatus applyReservationAndLedgerOnSuccess(
            UUID tenantId, ReservationResponse res, PaymentIntentRow intent, Instant now) {
        LedgerAccountCode assetAccount = intent.method().isBankChannel()
                ? LedgerAccountCode.BANK_CLEARING
                : LedgerAccountCode.CASH_ON_HAND;

        if (intent.kind() == PaymentKind.DEPOSIT) {
            int updated = reservationRepo.updateStatus(
                    tenantId, res.id(), ReservationStatus.HOLD, ReservationStatus.CONFIRMED, now);
            if (updated != 1) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "RESERVATION_STATE_CHANGED",
                        "Reservation could not transition from HOLD to CONFIRMED.");
            }
            ledgerService.postEntry(
                    tenantId,
                    "DEPOSIT_PAYMENT",
                    intent.id(),
                    "Deposit received for reservation " + res.id(),
                    List.of(
                            PostingLine.debit(assetAccount, intent.amountTry()),
                            PostingLine.credit(LedgerAccountCode.DEPOSIT_LIABILITY, intent.amountTry())));
            outboxService.enqueueForTenant(
                    tenantId,
                    "RESERVATION",
                    res.id(),
                    "RESERVATION_CONFIRMED",
                    Map.of(
                            "reservationId", res.id().toString(),
                            "paymentIntentId", intent.id().toString(),
                            "amountTry", intent.amountTry().toPlainString()));
            return ReservationStatus.CONFIRMED;
        }

        int updated = reservationRepo.updateStatus(
                tenantId, res.id(), ReservationStatus.CONFIRMED, ReservationStatus.PAID_IN_FULL, now);
        if (updated != 1) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "RESERVATION_STATE_CHANGED",
                    "Reservation could not transition from CONFIRMED to PAID_IN_FULL.");
        }
        ledgerService.postEntry(
                tenantId,
                "REMAINDER_PAYMENT",
                intent.id(),
                "Remainder received & full stay revenue recognized for reservation " + res.id(),
                List.of(
                        PostingLine.debit(assetAccount, intent.amountTry()),
                        PostingLine.debit(LedgerAccountCode.DEPOSIT_LIABILITY, res.depositAmountTry()),
                        PostingLine.credit(LedgerAccountCode.BOOKING_REVENUE, res.totalAmountTry())));

        if (res.channel() == BookingChannel.AGENCY
                && res.agencyCommissionRatio().compareTo(BigDecimal.ZERO) > 0) {
            BigDecimal commission = res.totalAmountTry()
                    .multiply(res.agencyCommissionRatio())
                    .setScale(2, RoundingMode.HALF_UP);
            if (commission.compareTo(BigDecimal.ZERO) > 0) {
                ledgerService.postEntry(
                        tenantId,
                        "AGENCY_COMMISSION_ACCRUAL",
                        res.id(),
                        "Agency commission accrued for reservation " + res.id(),
                        List.of(
                                PostingLine.debit(LedgerAccountCode.AGENCY_COMMISSION, commission),
                                PostingLine.credit(LedgerAccountCode.AGENCY_PAYABLE, commission)));
            }
        }

        outboxService.enqueueForTenant(
                tenantId,
                "RESERVATION",
                res.id(),
                "RESERVATION_PAID_IN_FULL",
                Map.of(
                        "reservationId", res.id().toString(),
                        "paymentIntentId", intent.id().toString(),
                        "totalAmountTry", res.totalAmountTry().toPlainString()));
        return ReservationStatus.PAID_IN_FULL;
    }

    private PaymentResponse markBankPaymentUnknown(UUID intentId) {
        PaymentIntentRow intent = intentRepo.findByIdForUpdate(intentId)
                .orElseThrow(() -> new IllegalStateException("PaymentIntent not found: " + intentId));
        Instant now = clock.instant();
        intentRepo.transitionStatus(
                intent.id(), PaymentStatus.PENDING, PaymentStatus.UNKNOWN, null, "Gateway timeout; polling", now);
        ReservationResponse res =
                reservationRepo.findById(intent.tenantId(), intent.reservationId()).orElseThrow();
        return new PaymentResponse(
                intent.id(),
                res.id(),
                intent.kind(),
                intent.method(),
                intent.amountTry(),
                intent.providerTxId(),
                PaymentStatus.UNKNOWN,
                res.status().name(),
                null,
                "Bank gateway timed out; status will be reconciled asynchronously.");
    }
}
