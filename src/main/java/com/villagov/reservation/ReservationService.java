package com.villagov.reservation;

import com.villagov.auth.TenantContext;
import com.villagov.common.ApiException;
import com.villagov.common.GlobalExceptionHandler;
import com.villagov.idempotency.IdempotencyService;
import com.villagov.idempotency.IdempotencyService.AcquireResult;
import com.villagov.ledger.LedgerAccountCode;
import com.villagov.ledger.LedgerDtos.PostingLine;
import com.villagov.ledger.LedgerService;
import com.villagov.outbox.OutboxService;
import com.villagov.payment.PaymentIntentRepository;
import com.villagov.property.AvailabilityCacheService;
import com.villagov.property.PropertyDtos.PropertyResponse;
import com.villagov.property.PropertyService;
import com.villagov.reservation.ReservationDtos.CreateHoldRequest;
import com.villagov.reservation.ReservationDtos.ReservationDetailResponse;
import com.villagov.reservation.ReservationDtos.ReservationResponse;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ReservationService {

    private static final String SCOPE_CREATE_HOLD = "CREATE_HOLD";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final PropertyService propertyService;
    private final ReservationRepository reservationRepository;
    private final PaymentIntentRepository paymentIntentRepository;
    private final LedgerService ledgerService;
    private final IdempotencyService idempotencyService;
    private final OutboxService outboxService;
    private final AvailabilityCacheService availabilityCache;
    private final TransactionTemplate txTemplate;
    private final Clock clock;
    private final ZoneId businessZoneId;
    private final long operatorHoldTtlMinutes;
    private final long publicHoldTtlMinutes;

    public ReservationService(
            PropertyService propertyService,
            ReservationRepository reservationRepository,
            PaymentIntentRepository paymentIntentRepository,
            LedgerService ledgerService,
            IdempotencyService idempotencyService,
            OutboxService outboxService,
            AvailabilityCacheService availabilityCache,
            TransactionTemplate txTemplate,
            Clock clock,
            ZoneId businessZoneId,
            @Value("${villagov.hold-ttl.operator-minutes:180}") long operatorHoldTtlMinutes,
            @Value("${villagov.hold-ttl.public-minutes:15}") long publicHoldTtlMinutes) {
        this.propertyService = propertyService;
        this.reservationRepository = reservationRepository;
        this.paymentIntentRepository = paymentIntentRepository;
        this.ledgerService = ledgerService;
        this.idempotencyService = idempotencyService;
        this.outboxService = outboxService;
        this.availabilityCache = availabilityCache;
        this.txTemplate = txTemplate;
        this.clock = clock;
        this.businessZoneId = businessZoneId;
        this.operatorHoldTtlMinutes = operatorHoldTtlMinutes;
        this.publicHoldTtlMinutes = publicHoldTtlMinutes;
    }

    public record HoldOutcome(int httpStatus, ReservationResponse body) {}

    public record PublicPhoneLimit(String last10Digits, int maxPerProperty, int maxPerTenant) {}

    public HoldOutcome createHold(String idempotencyKey, CreateHoldRequest req) {
        return createHold(idempotencyKey, req, null);
    }

    public HoldOutcome createHold(String idempotencyKey, CreateHoldRequest req, PublicPhoneLimit phoneLimit) {
        UUID tenantId = TenantContext.requireTenantId();
        LocalDate todayIstanbul = LocalDate.ofInstant(clock.instant(), businessZoneId);
        if (req.checkIn().isBefore(todayIstanbul)) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "CHECKIN_DATE_IN_PAST",
                    "Check-in date (" + req.checkIn() + ") cannot be before today (" + todayIstanbul + ").");
        }
        long nights = ChronoUnit.DAYS.between(req.checkIn(), req.checkOut());
        if (nights < 1 || nights > 60) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_STAY_PERIOD",
                    "Stay must be between 1 and 60 nights (checkOut > checkIn).");
        }

        String requestHash = idempotencyService.hashPayload(req);
        AcquireResult acquired = idempotencyService.acquire(SCOPE_CREATE_HOLD, idempotencyKey, requestHash);
        if (acquired.replay()) {
            ReservationResponse cached = idempotencyService.deserialize(
                    acquired.cachedResponse().responseBodyJson(), ReservationResponse.class);
            return new HoldOutcome(acquired.cachedResponse().httpStatus(), cached);
        }

        boolean isPublicRequest = phoneLimit != null;
        try {
            ReservationResponse created = txTemplate.execute(status -> {
                if (isPublicRequest) {
                    // Consistent lock order: phone lock before property lock to avoid cross-property deadlocks
                    reservationRepository.lockTenantPhoneForHold(tenantId, phoneLimit.last10Digits());
                }
                reservationRepository.lockPropertyForBooking(req.propertyId());

                Instant now = clock.instant();
                if (isPublicRequest) {
                    int activeOnProperty = reservationRepository.countActiveHoldsForPropertyByPhone(
                            tenantId, req.propertyId(), phoneLimit.last10Digits(), now);
                    if (activeOnProperty >= phoneLimit.maxPerProperty()) {
                        throw new ApiException(
                                HttpStatus.TOO_MANY_REQUESTS,
                                "ACTIVE_HOLD_LIMIT_REACHED",
                                "You already have an active unpaid hold for this property. Please wait until it expires or contact the host.",
                                60);
                    }
                    int activeOnTenant = reservationRepository.countActiveHoldsForTenantByPhone(
                            tenantId, phoneLimit.last10Digits(), now);
                    if (activeOnTenant >= phoneLimit.maxPerTenant()) {
                        throw new ApiException(
                                HttpStatus.TOO_MANY_REQUESTS,
                                "ACTIVE_HOLD_LIMIT_REACHED",
                                "Too many active unpaid holds for this phone number. Please complete payment or wait until existing holds expire.",
                                60);
                    }
                }

                PropertyResponse prop = propertyService.getOrThrow(req.propertyId());
                if (!prop.active()) {
                    throw new ApiException(
                            HttpStatus.CONFLICT, "PROPERTY_INACTIVE", "Property is not active.");
                }
                BigDecimal suggestedTotal = prop.nightlyRateTry()
                        .multiply(BigDecimal.valueOf(nights))
                        .setScale(2, RoundingMode.HALF_UP);
                BigDecimal total = (!isPublicRequest && req.totalAmountTry() != null)
                        ? req.totalAmountTry().setScale(2, RoundingMode.HALF_UP)
                        : suggestedTotal;
                BigDecimal cancelDepositRatio = prop.depositRatio().setScale(2, RoundingMode.HALF_UP);
                BigDecimal commissionRatio = req.channel() == BookingChannel.AGENCY
                        ? (req.agencyCommissionRatio() != null
                                ? req.agencyCommissionRatio().setScale(2, RoundingMode.HALF_UP)
                                : new BigDecimal("0.10"))
                        : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

                long ttlMinutes = isPublicRequest ? publicHoldTtlMinutes : operatorHoldTtlMinutes;
                Instant expiresAt = now.plus(ttlMinutes, ChronoUnit.MINUTES);
                UUID reservationId = UUID.randomUUID();
                String publicToken = generatePublicToken();
                String cleanNotes = (req.notes() == null || req.notes().isBlank()) ? null : req.notes().trim();

                ReservationResponse res = reservationRepository.insertHold(
                        reservationId,
                        tenantId,
                        req.propertyId(),
                        publicToken,
                        req.guestName().trim(),
                        req.guestPhone().trim(),
                        req.channel(),
                        commissionRatio,
                        req.checkIn(),
                        req.checkOut(),
                        total,
                        cancelDepositRatio,
                        cleanNotes,
                        expiresAt,
                        now);

                outboxService.enqueueForTenant(
                        tenantId,
                        "RESERVATION",
                        reservationId,
                        "RESERVATION_HOLD_CREATED",
                        Map.of(
                                "reservationId", reservationId.toString(),
                                "propertyId", req.propertyId().toString(),
                                "publicToken", publicToken,
                                "checkIn", req.checkIn().toString(),
                                "checkOut", req.checkOut().toString(),
                                "totalAmountTry", total.toPlainString(),
                                "holdExpiresAt", expiresAt.toString()));

                idempotencyService.completeInCurrentTx(
                        SCOPE_CREATE_HOLD, idempotencyKey, HttpStatus.CREATED.value(), res);
                return res;
            });

            availabilityCache.evictProperty(req.propertyId());
            return new HoldOutcome(HttpStatus.CREATED.value(), created);
        } catch (DataAccessException ex) {
            idempotencyService.release(SCOPE_CREATE_HOLD, idempotencyKey);
            if ("23P01".equals(GlobalExceptionHandler.extractSqlState(ex))) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "DATE_RANGE_UNAVAILABLE",
                        "Requested dates overlap an existing active reservation or hold.");
            }
            throw ex;
        } catch (RuntimeException ex) {
            idempotencyService.release(SCOPE_CREATE_HOLD, idempotencyKey);
            throw ex;
        }
    }

    public List<ReservationResponse> list(
            UUID propertyId,
            ReservationStatus status,
            LocalDate from,
            LocalDate to,
            String q,
            int limit) {
        return reservationRepository.search(
                TenantContext.requireTenantId(), propertyId, status, from, to, q, limit);
    }

    public ReservationDetailResponse getDetail(UUID reservationId) {
        UUID tenantId = TenantContext.requireTenantId();
        ReservationResponse reservation = reservationRepository.findById(tenantId, reservationId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "RESERVATION_NOT_FOUND", "Reservation not found: " + reservationId));
        return new ReservationDetailResponse(
                reservation, reservationRepository.findPaymentSummaries(tenantId, reservationId));
    }

    public ReservationResponse updateNotes(UUID reservationId, String notes) {
        UUID tenantId = TenantContext.requireTenantId();
        String cleanNotes = (notes == null || notes.isBlank()) ? null : notes.trim();
        int updated = reservationRepository.updateNotes(tenantId, reservationId, cleanNotes, clock.instant());
        if (updated == 0) {
            throw new ApiException(
                    HttpStatus.NOT_FOUND, "RESERVATION_NOT_FOUND", "Reservation not found: " + reservationId);
        }
        return reservationRepository.findById(tenantId, reservationId).orElseThrow();
    }

    public ReservationResponse updateTotal(UUID reservationId, BigDecimal newTotalAmountTry) {
        UUID tenantId = TenantContext.requireTenantId();
        BigDecimal normalizedNewTotal = newTotalAmountTry.setScale(2, RoundingMode.HALF_UP);

        record TotalOutcome(ReservationResponse response, boolean statusChanged) {}

        TotalOutcome outcome = txTemplate.execute(txStatus -> {
            ReservationResponse res = reservationRepository.findByIdForUpdate(tenantId, reservationId)
                    .orElseThrow(() -> new ApiException(
                            HttpStatus.NOT_FOUND,
                            "RESERVATION_NOT_FOUND",
                            "Reservation not found: " + reservationId));

            if (res.status() == ReservationStatus.PAID_IN_FULL) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "ALREADY_PAID_IN_FULL",
                        "Cannot modify total amount on a PAID_IN_FULL reservation.");
            }
            if (res.status() != ReservationStatus.HOLD && res.status() != ReservationStatus.CONFIRMED) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "INVALID_RESERVATION_STATE",
                        "Total amount can only be modified for HOLD or CONFIRMED reservations, current: "
                                + res.status());
            }
            if (paymentIntentRepository.hasInFlightNonRefundPayment(reservationId)) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "PAYMENT_IN_FLIGHT",
                        "Cannot modify total amount while a payment is PENDING or UNKNOWN at the bank.");
            }

            BigDecimal paid = paymentIntentRepository.sumSucceededNonRefundPayments(reservationId);
            if (normalizedNewTotal.compareTo(paid) < 0) {
                throw new ApiException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        "TOTAL_BELOW_PAID_AMOUNT",
                        "New total (" + normalizedNewTotal.toPlainString()
                                + ") cannot be less than already paid amount (" + paid.toPlainString() + ").");
            }

            ReservationStatus nextStatus =
                    (paid.compareTo(BigDecimal.ZERO) > 0 && normalizedNewTotal.compareTo(paid) == 0)
                            ? ReservationStatus.PAID_IN_FULL
                            : res.status();

            Instant now = clock.instant();
            int updated = reservationRepository.updateTotalAndStatus(
                    tenantId, reservationId, normalizedNewTotal, res.status(), nextStatus, now);
            if (updated != 1) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "RESERVATION_STATE_CHANGED",
                        "Reservation state changed concurrently while updating total.");
            }

            if (nextStatus == ReservationStatus.PAID_IN_FULL) {
                ledgerService.postEntry(
                        tenantId,
                        "REVENUE_RECOGNITION",
                        res.id(),
                        "Full stay revenue recognized after total adjustment for reservation " + res.id(),
                        List.of(
                                PostingLine.debit(LedgerAccountCode.DEPOSIT_LIABILITY, normalizedNewTotal),
                                PostingLine.credit(LedgerAccountCode.BOOKING_REVENUE, normalizedNewTotal)));

                if (res.channel() == BookingChannel.AGENCY
                        && res.agencyCommissionRatio().compareTo(BigDecimal.ZERO) > 0) {
                    BigDecimal commission = normalizedNewTotal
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
                                "totalAmountTry", normalizedNewTotal.toPlainString(),
                                "reason", "TOTAL_ADJUSTED_TO_PAID"));
            }

            outboxService.enqueueForTenant(
                    tenantId,
                    "RESERVATION",
                    res.id(),
                    "RESERVATION_TOTAL_CHANGED",
                    Map.of(
                            "reservationId", res.id().toString(),
                            "oldTotalAmountTry", res.totalAmountTry().toPlainString(),
                            "newTotalAmountTry", normalizedNewTotal.toPlainString(),
                            "status", nextStatus.name()));

            ReservationResponse refreshed = reservationRepository.findById(tenantId, reservationId).orElseThrow();
            return new TotalOutcome(refreshed, nextStatus != res.status());
        });

        if (outcome.statusChanged()) {
            availabilityCache.evictProperty(outcome.response().propertyId());
        }
        return outcome.response();
    }

    public ReservationResponse releaseHold(UUID reservationId) {
        UUID tenantId = TenantContext.requireTenantId();
        ReservationResponse released = txTemplate.execute(status -> {
            ReservationResponse res = reservationRepository.findByIdForUpdate(tenantId, reservationId)
                    .orElseThrow(() -> new ApiException(
                            HttpStatus.NOT_FOUND,
                            "RESERVATION_NOT_FOUND",
                            "Reservation not found: " + reservationId));

            if (res.status() == ReservationStatus.EXPIRED) {
                return res;
            }
            if (res.status() != ReservationStatus.HOLD) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "HOLD_RELEASE_NOT_ALLOWED",
                        "Only HOLD reservations can be manually released, current: " + res.status());
            }
            if (paymentIntentRepository.hasInFlightNonRefundPayment(reservationId)) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "PAYMENT_IN_FLIGHT",
                        "Cannot release hold while a payment is PENDING or UNKNOWN at the bank.");
            }

            Instant now = clock.instant();
            reservationRepository.updateStatus(
                    tenantId, reservationId, ReservationStatus.HOLD, ReservationStatus.EXPIRED, now);
            outboxService.enqueueForTenant(
                    tenantId,
                    "RESERVATION",
                    reservationId,
                    "RESERVATION_EXPIRED",
                    Map.of(
                            "reservationId", reservationId.toString(),
                            "propertyId", res.propertyId().toString(),
                            "reason", "MANUAL_RELEASE"));
            return reservationRepository.findById(tenantId, reservationId).orElseThrow();
        });
        availabilityCache.evictProperty(released.propertyId());
        return released;
    }

    public static String generatePublicToken() {
        byte[] bytes = new byte[24];
        SECURE_RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }
}
