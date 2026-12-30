package com.villagov.reservation;

import com.villagov.common.ApiException;
import com.villagov.common.GlobalExceptionHandler;
import com.villagov.idempotency.IdempotencyService;
import com.villagov.idempotency.IdempotencyService.AcquireResult;
import com.villagov.outbox.OutboxService;
import com.villagov.property.AvailabilityCacheService;
import com.villagov.property.PropertyDtos.PropertyResponse;
import com.villagov.property.PropertyService;
import com.villagov.reservation.ReservationDtos.CreateHoldRequest;
import com.villagov.reservation.ReservationDtos.ReservationDetailResponse;
import com.villagov.reservation.ReservationDtos.ReservationResponse;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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

    private final PropertyService propertyService;
    private final ReservationRepository reservationRepository;
    private final IdempotencyService idempotencyService;
    private final OutboxService outboxService;
    private final AvailabilityCacheService availabilityCache;
    private final TransactionTemplate txTemplate;
    private final Clock clock;
    private final long holdTtlMinutes;

    public ReservationService(
            PropertyService propertyService,
            ReservationRepository reservationRepository,
            IdempotencyService idempotencyService,
            OutboxService outboxService,
            AvailabilityCacheService availabilityCache,
            TransactionTemplate txTemplate,
            Clock clock,
            @Value("${villagov.hold-ttl-minutes:15}") long holdTtlMinutes) {
        this.propertyService = propertyService;
        this.reservationRepository = reservationRepository;
        this.idempotencyService = idempotencyService;
        this.outboxService = outboxService;
        this.availabilityCache = availabilityCache;
        this.txTemplate = txTemplate;
        this.clock = clock;
        this.holdTtlMinutes = holdTtlMinutes;
    }

    public record HoldOutcome(int httpStatus, ReservationResponse body) {}

    public HoldOutcome createHold(String idempotencyKey, CreateHoldRequest req) {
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

        try {
            ReservationResponse created = txTemplate.execute(status -> {
                reservationRepository.lockPropertyForBooking(req.propertyId());
                PropertyResponse prop = propertyService.getOrThrow(req.propertyId());
                if (!prop.active()) {
                    throw new ApiException(
                            HttpStatus.CONFLICT, "PROPERTY_INACTIVE", "Property is not active.");
                }
                BigDecimal total = prop.nightlyRateTry()
                        .multiply(BigDecimal.valueOf(nights))
                        .setScale(2, RoundingMode.HALF_UP);
                BigDecimal deposit = total.multiply(prop.depositRatio())
                        .setScale(2, RoundingMode.HALF_UP);
                BigDecimal commissionRatio = req.channel() == BookingChannel.AGENCY
                        ? (req.agencyCommissionRatio() != null
                                ? req.agencyCommissionRatio().setScale(2, RoundingMode.HALF_UP)
                                : new BigDecimal("0.10"))
                        : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

                Instant now = clock.instant();
                Instant expiresAt = now.plus(holdTtlMinutes, ChronoUnit.MINUTES);
                UUID reservationId = UUID.randomUUID();

                ReservationResponse res = reservationRepository.insertHold(
                        reservationId,
                        req.propertyId(),
                        req.guestName().trim(),
                        req.guestPhone().trim(),
                        req.channel(),
                        commissionRatio,
                        req.checkIn(),
                        req.checkOut(),
                        total,
                        deposit,
                        expiresAt,
                        now);

                outboxService.enqueue(
                        "RESERVATION",
                        reservationId,
                        "RESERVATION_HOLD_CREATED",
                        Map.of(
                                "reservationId", reservationId.toString(),
                                "propertyId", req.propertyId().toString(),
                                "checkIn", req.checkIn().toString(),
                                "checkOut", req.checkOut().toString(),
                                "depositAmountTry", deposit.toPlainString(),
                                "holdExpiresAt", expiresAt.toString()));
                return res;
            });

            idempotencyService.complete(SCOPE_CREATE_HOLD, idempotencyKey, HttpStatus.CREATED.value(), created);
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

    public ReservationDetailResponse getDetail(UUID reservationId) {
        ReservationResponse reservation = reservationRepository.findById(reservationId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "RESERVATION_NOT_FOUND", "Reservation not found: " + reservationId));
        return new ReservationDetailResponse(reservation, reservationRepository.findPaymentSummaries(reservationId));
    }
}
