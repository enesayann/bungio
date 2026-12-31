package com.villagov.payment;

import com.villagov.ledger.LedgerAccountCode;
import com.villagov.ledger.LedgerDtos.PostingLine;
import com.villagov.ledger.LedgerService;
import com.villagov.outbox.OutboxService;
import com.villagov.payment.MockBankGateway.BankTxState;
import com.villagov.payment.MockBankGateway.GatewayOutcome;
import com.villagov.payment.PaymentIntentRepository.PaymentIntentRow;
import com.villagov.property.AvailabilityCacheService;
import com.villagov.reservation.ReservationDtos.ReservationResponse;
import com.villagov.reservation.ReservationRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class PaymentAndRefundWorker {

    private final PaymentIntentRepository intentRepo;
    private final ReservationRepository reservationRepo;
    private final PaymentService paymentService;
    private final LedgerService ledgerService;
    private final OutboxService outboxService;
    private final MockBankGateway mockBankGateway;
    private final AvailabilityCacheService availabilityCache;
    private final TransactionTemplate txTemplate;
    private final Clock clock;
    private final boolean workersEnabled;
    private final long leaseSeconds;
    private final long stalePendingSeconds;

    public PaymentAndRefundWorker(
            PaymentIntentRepository intentRepo,
            ReservationRepository reservationRepo,
            PaymentService paymentService,
            LedgerService ledgerService,
            OutboxService outboxService,
            MockBankGateway mockBankGateway,
            AvailabilityCacheService availabilityCache,
            TransactionTemplate txTemplate,
            Clock clock,
            @Value("${villagov.workers.enabled:true}") boolean workersEnabled,
            @Value("${villagov.outbox.lease-seconds:30}") long leaseSeconds,
            @Value("${villagov.payment.stale-pending-seconds:60}") long stalePendingSeconds) {
        this.intentRepo = intentRepo;
        this.reservationRepo = reservationRepo;
        this.paymentService = paymentService;
        this.ledgerService = ledgerService;
        this.outboxService = outboxService;
        this.mockBankGateway = mockBankGateway;
        this.availabilityCache = availabilityCache;
        this.txTemplate = txTemplate;
        this.clock = clock;
        this.workersEnabled = workersEnabled;
        this.leaseSeconds = leaseSeconds;
        this.stalePendingSeconds = stalePendingSeconds;
    }

    @Scheduled(fixedDelayString = "${villagov.workers.payment-worker-interval-ms:5000}")
    public void scheduledRun() {
        if (!workersEnabled) {
            return;
        }
        pollStalePendingPayments(50, stalePendingSeconds);
        pollUnknownIntents(50);
        processPendingRefunds(50, MockBankMode.SUCCESS, 60);
    }

    public int pollStalePendingPayments(int limit, long staleSeconds) {
        Instant now = clock.instant();
        Instant staleBefore = now.minusSeconds(staleSeconds);
        List<PaymentIntentRow> stalePendings =
                intentRepo.claimStalePendingPayments(staleBefore, now, now.plusSeconds(leaseSeconds), limit);
        int resolved = 0;
        for (PaymentIntentRow intent : stalePendings) {
            BankTxState bankState = mockBankGateway.queryStatus(intent.providerTxId());
            if (bankState == BankTxState.SUCCEEDED) {
                UUID propId = txTemplate.execute(s -> {
                    paymentService.finalizeSuccessfulBankPayment(intent.id());
                    return reservationRepo.findById(intent.tenantId(), intent.reservationId())
                            .map(ReservationResponse::propertyId)
                            .orElse(null);
                });
                if (propId != null) {
                    availabilityCache.evictProperty(propId);
                }
                resolved++;
            } else if (bankState == BankTxState.FAILED || bankState == BankTxState.NOT_FOUND) {
                txTemplate.executeWithoutResult(s -> intentRepo.transitionStatus(
                        intent.id(),
                        PaymentStatus.PENDING,
                        PaymentStatus.FAILED,
                        null,
                        "Stale PENDING payment reconciled as " + bankState,
                        clock.instant()));
                resolved++;
            }
        }
        return resolved;
    }

    public int pollUnknownIntents(int limit) {
        Instant now = clock.instant();
        List<PaymentIntentRow> unknowns = intentRepo.claimUnknownIntents(now, now.plusSeconds(leaseSeconds), limit);
        int resolved = 0;
        for (PaymentIntentRow intent : unknowns) {
            BankTxState bankState = mockBankGateway.queryStatus(intent.providerTxId());
            if (bankState == BankTxState.SUCCEEDED) {
                if (intent.kind() == PaymentKind.REFUND) {
                    txTemplate.executeWithoutResult(s -> finalizeRefundSuccess(intent.id()));
                } else {
                    UUID propId = txTemplate.execute(s -> {
                        paymentService.finalizeSuccessfulBankPayment(intent.id());
                        return reservationRepo.findById(intent.tenantId(), intent.reservationId())
                                .map(ReservationResponse::propertyId)
                                .orElse(null);
                    });
                    if (propId != null) {
                        availabilityCache.evictProperty(propId);
                    }
                }
                resolved++;
            } else if (bankState == BankTxState.FAILED || bankState == BankTxState.NOT_FOUND) {
                txTemplate.executeWithoutResult(s -> intentRepo.transitionStatus(
                        intent.id(),
                        PaymentStatus.UNKNOWN,
                        PaymentStatus.FAILED,
                        null,
                        "Bank status check returned " + bankState,
                        clock.instant()));
                resolved++;
            }
        }
        return resolved;
    }

    public int processPendingRefunds(int limit, MockBankMode mode) {
        return processPendingRefunds(limit, mode, 0);
    }

    public int processPendingRefunds(int limit, MockBankMode mode, long failedRetryDelaySeconds) {
        Instant now = clock.instant();
        Instant retryBefore = now.minusSeconds(Math.max(0, failedRetryDelaySeconds));
        List<PaymentIntentRow> refunds =
                intentRepo.claimRetryableRefunds(retryBefore, now, now.plusSeconds(leaseSeconds), limit);
        int processed = 0;
        for (PaymentIntentRow refund : refunds) {
            GatewayOutcome outcome = mockBankGateway.refund(refund.providerTxId(), refund.amountTry(), mode);
            switch (outcome) {
                case SUCCEEDED -> txTemplate.executeWithoutResult(s -> finalizeRefundSuccess(refund.id()));
                case TIMEOUT -> txTemplate.executeWithoutResult(s -> intentRepo.transitionStatus(
                        refund.id(),
                        refund.status(),
                        PaymentStatus.UNKNOWN,
                        null,
                        "Refund gateway timeout; polling",
                        clock.instant()));
                case DECLINED -> txTemplate.executeWithoutResult(s -> intentRepo.transitionStatus(
                        refund.id(),
                        refund.status(),
                        PaymentStatus.FAILED,
                        null,
                        "Refund declined by mock bank",
                        clock.instant()));
            }
            processed++;
        }
        return processed;
    }

    private void finalizeRefundSuccess(UUID refundIntentId) {
        PaymentIntentRow refund = intentRepo.findByIdForUpdate(refundIntentId)
                .orElseThrow(() -> new IllegalStateException("Refund intent not found: " + refundIntentId));
        if (refund.status() == PaymentStatus.SUCCEEDED) {
            return;
        }
        Instant now = clock.instant();
        int transitioned = intentRepo.transitionStatus(
                refund.id(), refund.status(), PaymentStatus.SUCCEEDED, now, null, now);
        if (transitioned != 1) {
            return;
        }

        UUID tenantId = refund.tenantId();
        boolean revenueRecognized = ledgerService.hasRevenueRecognized(tenantId, refund.reservationId());

        LedgerAccountCode sourceAccount = revenueRecognized
                ? LedgerAccountCode.BOOKING_REVENUE
                : LedgerAccountCode.DEPOSIT_LIABILITY;

        ledgerService.postEntry(
                tenantId,
                "REFUND_SETTLEMENT",
                refund.id(),
                "Bank refund settled for reservation " + refund.reservationId(),
                List.of(
                        PostingLine.debit(sourceAccount, refund.amountTry()),
                        PostingLine.credit(LedgerAccountCode.BANK_CLEARING, refund.amountTry())));

        outboxService.enqueueForTenant(
                tenantId,
                "PAYMENT",
                refund.id(),
                "REFUND_SETTLED",
                Map.of(
                        "refundIntentId", refund.id().toString(),
                        "reservationId", refund.reservationId().toString(),
                        "amountTry", refund.amountTry().toPlainString()));
    }
}
