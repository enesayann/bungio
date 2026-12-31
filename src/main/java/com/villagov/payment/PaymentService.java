package com.villagov.payment;

import com.villagov.auth.TenantContext;
import com.villagov.common.ApiException;
import com.villagov.common.GlobalExceptionHandler;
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
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PaymentService {

    private static final String SCOPE_PAY = "PAY_RESERVATION";
    private static final String SCOPE_REVERSE = "REVERSE_PAYMENT";

    private final ReservationRepository reservationRepo;
    private final PaymentIntentRepository intentRepo;
    private final LedgerService ledgerService;
    private final OutboxService outboxService;
    private final IdempotencyService idempotencyService;
    private final MockBankGateway mockBankGateway;
    private final AvailabilityCacheService availabilityCache;
    private final TransactionTemplate txTemplate;
    private final Clock clock;
    private final boolean bankGatewayEnabled;
    private final long operatorHoldTtlMinutes;

    public PaymentService(
            ReservationRepository reservationRepo,
            PaymentIntentRepository intentRepo,
            LedgerService ledgerService,
            OutboxService outboxService,
            IdempotencyService idempotencyService,
            MockBankGateway mockBankGateway,
            AvailabilityCacheService availabilityCache,
            TransactionTemplate txTemplate,
            Clock clock,
            @Value("${villagov.payment.bank-gateway-enabled:false}") boolean bankGatewayEnabled,
            @Value("${villagov.hold-ttl.operator-minutes:180}") long operatorHoldTtlMinutes) {
        this.reservationRepo = reservationRepo;
        this.intentRepo = intentRepo;
        this.ledgerService = ledgerService;
        this.outboxService = outboxService;
        this.idempotencyService = idempotencyService;
        this.mockBankGateway = mockBankGateway;
        this.availabilityCache = availabilityCache;
        this.txTemplate = txTemplate;
        this.clock = clock;
        this.bankGatewayEnabled = bankGatewayEnabled;
        this.operatorHoldTtlMinutes = operatorHoldTtlMinutes;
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
        if (req.amountTry() == null || req.amountTry().compareTo(new BigDecimal("0.01")) < 0) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_AMOUNT",
                    "Payment amount must be greater than zero.");
        }
        BigDecimal normalizedAmount = req.amountTry().setScale(2, RoundingMode.HALF_UP);
        String normalizedBankRef = (req.method().isBankChannel()
                && req.bankReference() != null
                && !req.bankReference().isBlank())
                ? req.bankReference().trim()
                : null;

        String hash = idempotencyService.hashPayload(Map.of(
                "reservationId", reservationId.toString(),
                "method", req.method().name(),
                "amountTry", normalizedAmount.toPlainString(),
                "bankReference", normalizedBankRef != null ? normalizedBankRef : ""));

        AcquireResult acquired = idempotencyService.acquire(SCOPE_PAY, idempotencyKey, hash);
        if (acquired.replay()) {
            PaymentResponse cached = idempotencyService.deserialize(
                    acquired.cachedResponse().responseBodyJson(), PaymentResponse.class);
            return new PaymentOutcome(acquired.cachedResponse().httpStatus(), cached);
        }

        boolean bankIntentCommitted = false;
        try {
            if (!bankGatewayEnabled || !req.method().isBankChannel()) {
                PaymentResponse response = txTemplate.execute(status -> {
                    PaymentResponse resp = processManualPayment(
                            tenantId, reservationId, req.method(), normalizedAmount, normalizedBankRef);
                    idempotencyService.completeInCurrentTx(SCOPE_PAY, idempotencyKey, HttpStatus.OK.value(), resp);
                    return resp;
                });
                reservationRepo.findById(tenantId, reservationId)
                        .ifPresent(r -> availabilityCache.evictProperty(r.propertyId()));
                return new PaymentOutcome(HttpStatus.OK.value(), response);
            }

            PendingSetup setup = txTemplate.execute(
                    status -> createPendingBankIntent(tenantId, reservationId, req.method(), normalizedAmount));
            bankIntentCommitted = true;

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
        } catch (DataAccessException ex) {
            if (!bankIntentCommitted) {
                idempotencyService.release(SCOPE_PAY, idempotencyKey);
            }
            if ("23505".equals(GlobalExceptionHandler.extractSqlState(ex))) {
                String constraint = GlobalExceptionHandler.extractConstraintName(ex);
                if (constraint != null && constraint.contains("provider_tx")) {
                    throw new ApiException(
                            HttpStatus.CONFLICT,
                            "DUPLICATE_BANK_REFERENCE",
                            "A payment with this bank reference already exists for this tenant.");
                }
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "PAYMENT_IN_FLIGHT",
                        "Another payment is currently PENDING or UNKNOWN for reservation " + reservationId);
            }
            throw ex;
        } catch (RuntimeException ex) {
            if (!bankIntentCommitted) {
                idempotencyService.release(SCOPE_PAY, idempotencyKey);
            }
            throw ex;
        }
    }

    private PaymentResponse processManualPayment(
            UUID tenantId, UUID reservationId, PaymentMethod method, BigDecimal amount, String bankReference) {
        ReservationResponse res = reservationRepo.findByIdForUpdate(tenantId, reservationId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "RESERVATION_NOT_FOUND", "Reservation not found: " + reservationId));
        Instant now = clock.instant();
        validatePaymentAllowed(res, amount, now);

        String providerTxId = method.isBankChannel() ? bankReference : null;
        UUID intentId = UUID.randomUUID();
        PaymentIntentRow intent = intentRepo.insert(
                intentId,
                tenantId,
                reservationId,
                PaymentKind.PAYMENT,
                amount,
                method,
                providerTxId,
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
                providerTxId,
                PaymentStatus.SUCCEEDED,
                nextStatus.name(),
                now,
                method.isBankChannel()
                        ? "Payment recorded manually."
                        : "Cash payment settled to CASH_ON_HAND.");
    }

    private PendingSetup createPendingBankIntent(
            UUID tenantId, UUID reservationId, PaymentMethod method, BigDecimal amount) {
        ReservationResponse res = reservationRepo.findByIdForUpdate(tenantId, reservationId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "RESERVATION_NOT_FOUND", "Reservation not found: " + reservationId));
        Instant now = clock.instant();
        validatePaymentAllowed(res, amount, now);

        UUID intentId = UUID.randomUUID();
        String providerTxId = "VG-" + intentId;
        PaymentIntentRow intent = intentRepo.insert(
                intentId,
                tenantId,
                reservationId,
                PaymentKind.PAYMENT,
                amount,
                method,
                providerTxId,
                PaymentStatus.PENDING,
                null,
                now);
        // Bump reservation version so any concurrent HoldExpirySweeper re-checks under EvalPlanQual
        // and observes the newly committed PENDING intent instead of expiring the hold.
        reservationRepo.touchVersion(tenantId, reservationId, now);
        return new PendingSetup(intent, res.propertyId(), res);
    }

    private void validatePaymentAllowed(ReservationResponse res, BigDecimal amount, Instant now) {
        if (res.status() == ReservationStatus.PAID_IN_FULL) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "ALREADY_PAID_IN_FULL",
                    "Reservation is already paid in full.");
        }
        if (res.status() != ReservationStatus.HOLD && res.status() != ReservationStatus.CONFIRMED) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "INVALID_RESERVATION_STATE",
                    "Payments require HOLD or CONFIRMED status, current: " + res.status());
        }
        if (res.status() == ReservationStatus.HOLD
                && res.holdExpiresAt() != null
                && !res.holdExpiresAt().isAfter(now)) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "HOLD_EXPIRED", "Reservation hold has already expired.");
        }
        if (intentRepo.hasInFlightNonRefundPayment(res.id())) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "PAYMENT_IN_FLIGHT",
                    "Another payment is currently PENDING or UNKNOWN for reservation " + res.id());
        }
        BigDecimal paid = intentRepo.sumSucceededNonRefundPayments(res.id());
        BigDecimal remaining = res.totalAmountTry().subtract(paid).setScale(2, RoundingMode.HALF_UP);
        if (remaining.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "ALREADY_PAID_IN_FULL", "No remaining balance due on this reservation.");
        }
        if (amount.compareTo(remaining) > 0) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "PAYMENT_EXCEEDS_REMAINING",
                    "Payment amount (" + amount.toPlainString()
                            + ") exceeds remaining balance (" + remaining.toPlainString() + ").");
        }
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

        if (intent.kind() != PaymentKind.REFUND
                && (res.status() == ReservationStatus.EXPIRED || res.status() == ReservationStatus.CANCELLED)) {
            ledgerService.postEntry(
                    tenantId,
                    "LATE_PAYMENT_RECEIPT",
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

        ledgerService.postEntry(
                tenantId,
                "PAYMENT_RECEIPT",
                intent.id(),
                "Payment received for reservation " + res.id(),
                List.of(
                        PostingLine.debit(assetAccount, intent.amountTry()),
                        PostingLine.credit(LedgerAccountCode.DEPOSIT_LIABILITY, intent.amountTry())));

        BigDecimal totalPaidNow = intentRepo.sumSucceededNonRefundPayments(res.id());
        if (totalPaidNow.compareTo(res.totalAmountTry()) >= 0) {
            int updated = reservationRepo.updateStatus(
                    tenantId, res.id(), res.status(), ReservationStatus.PAID_IN_FULL, now);
            if (updated != 1) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "RESERVATION_STATE_CHANGED",
                        "Reservation could not transition to PAID_IN_FULL.");
            }

            if (!ledgerService.hasRevenueRecognized(tenantId, res.id())) {
                // First recognition uses reservation ID; subsequent recognitions after a reversal use payment intent ID
                UUID revRefId = ledgerService.hasRevenueRecognitionRef(tenantId, res.id()) ? intent.id() : res.id();
                ledgerService.postEntry(
                        tenantId,
                        "REVENUE_RECOGNITION",
                        revRefId,
                        res.id(),
                        "Full stay revenue recognized for reservation " + res.id(),
                        List.of(
                                PostingLine.debit(LedgerAccountCode.DEPOSIT_LIABILITY, res.totalAmountTry()),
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
                                revRefId,
                                res.id(),
                                "Agency commission accrued for reservation " + res.id(),
                                List.of(
                                        PostingLine.debit(LedgerAccountCode.AGENCY_COMMISSION, commission),
                                        PostingLine.credit(LedgerAccountCode.AGENCY_PAYABLE, commission)));
                    }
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

        if (res.status() == ReservationStatus.HOLD) {
            int updated = reservationRepo.updateStatus(
                    tenantId, res.id(), ReservationStatus.HOLD, ReservationStatus.CONFIRMED, now);
            if (updated != 1) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "RESERVATION_STATE_CHANGED",
                        "Reservation could not transition from HOLD to CONFIRMED.");
            }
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

        outboxService.enqueueForTenant(
                tenantId,
                "RESERVATION",
                res.id(),
                "RESERVATION_PAYMENT_RECEIVED",
                Map.of(
                        "reservationId", res.id().toString(),
                        "paymentIntentId", intent.id().toString(),
                        "amountTry", intent.amountTry().toPlainString()));
        return ReservationStatus.CONFIRMED;
    }

    public PaymentResponse reversePayment(
            UUID reservationId, UUID paymentIntentId, String idempotencyKey, String reason) {
        UUID tenantId = TenantContext.requireTenantId();
        String cleanReason = (reason == null || reason.isBlank()) ? "Hatali odeme duzeltmesi" : reason.trim();
        String hash = idempotencyService.hashPayload(Map.of(
                "reservationId", reservationId.toString(),
                "paymentIntentId", paymentIntentId.toString(),
                "reason", cleanReason));
        AcquireResult acquired = idempotencyService.acquire(SCOPE_REVERSE, idempotencyKey, hash);
        if (acquired.replay()) {
            return idempotencyService.deserialize(
                    acquired.cachedResponse().responseBodyJson(), PaymentResponse.class);
        }

        record ReverseOutcome(PaymentResponse response, UUID propertyId) {}

        try {
            ReverseOutcome outcome = txTemplate.execute(status -> {
                ReservationResponse res = reservationRepo.findByIdForUpdate(tenantId, reservationId)
                        .orElseThrow(() -> new ApiException(
                                HttpStatus.NOT_FOUND,
                                "RESERVATION_NOT_FOUND",
                                "Reservation not found: " + reservationId));
                if (res.status() != ReservationStatus.CONFIRMED && res.status() != ReservationStatus.PAID_IN_FULL) {
                    throw new ApiException(
                            HttpStatus.CONFLICT,
                            "INVALID_RESERVATION_STATE",
                            "Payments can only be reversed on CONFIRMED or PAID_IN_FULL reservations.");
                }
                if (intentRepo.hasActivePendingOrUnknownIntent(res.id())) {
                    throw new ApiException(
                            HttpStatus.CONFLICT,
                            "PAYMENT_IN_FLIGHT",
                            "Cannot reverse a payment while another payment or refund is PENDING or UNKNOWN.");
                }

                PaymentIntentRow original = intentRepo.findByIdForUpdate(paymentIntentId)
                        .filter(p -> p.tenantId().equals(tenantId) && p.reservationId().equals(reservationId))
                        .orElseThrow(() -> new ApiException(
                                HttpStatus.NOT_FOUND,
                                "PAYMENT_NOT_FOUND",
                                "Payment intent not found: " + paymentIntentId));
                if (original.status() != PaymentStatus.SUCCEEDED
                        || original.kind() == PaymentKind.REFUND
                        || original.kind() == PaymentKind.REVERSAL) {
                    throw new ApiException(
                            HttpStatus.CONFLICT,
                            "PAYMENT_NOT_REVERSIBLE",
                            "Only succeeded incoming payments can be reversed.");
                }
                if (intentRepo.isReversed(original.id())) {
                    throw new ApiException(
                            HttpStatus.CONFLICT,
                            "PAYMENT_ALREADY_REVERSED",
                            "This payment has already been reversed.");
                }

                Instant now = clock.instant();
                UUID reversalId = UUID.randomUUID();
                intentRepo.insert(
                        reversalId,
                        tenantId,
                        res.id(),
                        PaymentKind.REVERSAL,
                        original.amountTry(),
                        original.method(),
                        null,
                        PaymentStatus.SUCCEEDED,
                        now,
                        now,
                        original.id());
                intentRepo.markReversed(original.id(), now);

                // Reverse revenue recognition first if reservation was PAID_IN_FULL
                if (res.status() == ReservationStatus.PAID_IN_FULL
                        && ledgerService.hasRevenueRecognized(tenantId, res.id())) {
                    ledgerService.postEntry(
                            tenantId,
                            "REVENUE_REVERSAL",
                            reversalId,
                            res.id(),
                            "Revenue reversed due to payment correction for reservation " + res.id(),
                            List.of(
                                    PostingLine.debit(LedgerAccountCode.BOOKING_REVENUE, res.totalAmountTry()),
                                    PostingLine.credit(LedgerAccountCode.DEPOSIT_LIABILITY, res.totalAmountTry())));
                    if (res.channel() == BookingChannel.AGENCY
                            && res.agencyCommissionRatio().compareTo(BigDecimal.ZERO) > 0) {
                        BigDecimal commission = res.totalAmountTry()
                                .multiply(res.agencyCommissionRatio())
                                .setScale(2, RoundingMode.HALF_UP);
                        if (commission.compareTo(BigDecimal.ZERO) > 0) {
                            ledgerService.postEntry(
                                    tenantId,
                                    "AGENCY_COMMISSION_REVERSAL",
                                    reversalId,
                                    res.id(),
                                    "Agency commission reversed due to payment correction for reservation " + res.id(),
                                    List.of(
                                            PostingLine.debit(LedgerAccountCode.AGENCY_PAYABLE, commission),
                                            PostingLine.credit(LedgerAccountCode.AGENCY_COMMISSION, commission)));
                        }
                    }
                }

                LedgerAccountCode assetAccount = original.method().isBankChannel()
                        ? LedgerAccountCode.BANK_CLEARING
                        : LedgerAccountCode.CASH_ON_HAND;
                ledgerService.postEntry(
                        tenantId,
                        "PAYMENT_REVERSAL",
                        reversalId,
                        "Payment reversal (" + cleanReason + ") for intent " + original.id(),
                        List.of(
                                PostingLine.debit(LedgerAccountCode.DEPOSIT_LIABILITY, original.amountTry()),
                                PostingLine.credit(assetAccount, original.amountTry())));

                BigDecimal newPaid = intentRepo.sumSucceededNonRefundPayments(res.id());
                ReservationStatus nextStatus;
                if (newPaid.compareTo(BigDecimal.ZERO) <= 0) {
                    nextStatus = ReservationStatus.HOLD;
                    reservationRepo.updateStatus(tenantId, res.id(), res.status(), ReservationStatus.HOLD, now);
                    reservationRepo.updateHoldExpiresAt(
                            tenantId, res.id(), now.plus(operatorHoldTtlMinutes, ChronoUnit.MINUTES), now);
                } else if (newPaid.compareTo(res.totalAmountTry()) < 0) {
                    nextStatus = ReservationStatus.CONFIRMED;
                    if (res.status() != ReservationStatus.CONFIRMED) {
                        reservationRepo.updateStatus(tenantId, res.id(), res.status(), ReservationStatus.CONFIRMED, now);
                    }
                } else {
                    nextStatus = ReservationStatus.PAID_IN_FULL;
                }

                outboxService.enqueueForTenant(
                        tenantId,
                        "RESERVATION",
                        res.id(),
                        "PAYMENT_REVERSED",
                        Map.of(
                                "reservationId", res.id().toString(),
                                "originalIntentId", original.id().toString(),
                                "reversalIntentId", reversalId.toString(),
                                "amountTry", original.amountTry().toPlainString(),
                                "reason", cleanReason));

                PaymentResponse resp = new PaymentResponse(
                        reversalId,
                        res.id(),
                        PaymentKind.REVERSAL,
                        original.method(),
                        original.amountTry(),
                        null,
                        PaymentStatus.SUCCEEDED,
                        nextStatus.name(),
                        now,
                        "Payment reversed.");
                idempotencyService.completeInCurrentTx(SCOPE_REVERSE, idempotencyKey, HttpStatus.OK.value(), resp);
                return new ReverseOutcome(resp, res.propertyId());
            });
            availabilityCache.evictProperty(outcome.propertyId());
            return outcome.response();
        } catch (RuntimeException ex) {
            idempotencyService.release(SCOPE_REVERSE, idempotencyKey);
            throw ex;
        }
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
