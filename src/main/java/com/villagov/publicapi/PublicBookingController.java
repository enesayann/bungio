package com.villagov.publicapi;

import com.villagov.auth.AuthDtos.TenantProfile;
import com.villagov.auth.AuthService;
import com.villagov.auth.TenantContext;
import com.villagov.common.ApiException;
import com.villagov.property.PropertyDtos.AvailabilityResponse;
import com.villagov.property.PropertyDtos.PropertyResponse;
import com.villagov.property.PropertyRepository;
import com.villagov.property.PropertyRepository.PropertyWithTenant;
import com.villagov.property.PropertyService;
import com.villagov.reservation.BookingChannel;
import com.villagov.reservation.ReservationDtos.CreateHoldRequest;
import com.villagov.reservation.ReservationDtos.ReservationResponse;
import com.villagov.reservation.ReservationRepository;
import com.villagov.reservation.ReservationRepository.ReservationWithTenant;
import com.villagov.reservation.ReservationService;
import com.villagov.reservation.ReservationService.HoldOutcome;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/public")
public class PublicBookingController {

    private static final String POLICY_SUMMARY =
            "Giris tarihine en az 7 gun kala yapilan iptallerde kapora tam iade edilir; "
                    + "7 gunden az kalan iptallerde kaporanin %50'si kesilir.";

    public record PublicBlockedRange(LocalDate checkIn, LocalDate checkOut) {}

    public record PublicPropertyView(
            String slug,
            String name,
            String district,
            int maxGuests,
            BigDecimal nightlyRateTry,
            BigDecimal depositRatio,
            String description,
            String coverImageUrl,
            String businessName,
            String businessWhatsappPhone,
            String cancellationPolicy,
            LocalDate availabilityFrom,
            LocalDate availabilityTo,
            List<PublicBlockedRange> occupiedRanges,
            List<LocalDate> availableDates) {}

    public record PublicCreateHoldRequest(
            @NotBlank @Size(max = 120) String guestName,
            @NotBlank @Size(max = 32) String guestPhone,
            @NotNull LocalDate checkIn,
            @NotNull LocalDate checkOut,
            @Size(max = 500) String notes) {}

    public record PublicReservationView(
            String publicToken,
            String status,
            String propertySlug,
            String propertyName,
            String district,
            String guestName,
            LocalDate checkIn,
            LocalDate checkOut,
            BigDecimal totalAmountTry,
            BigDecimal depositAmountTry,
            BigDecimal paidAmountTry,
            BigDecimal remainingAmountTry,
            Instant holdExpiresAt,
            String businessName,
            String businessWhatsappPhone,
            String ibanInfo,
            String accountHolder,
            String cancellationPolicy) {}

    private final PropertyService propertyService;
    private final PropertyRepository propertyRepository;
    private final ReservationService reservationService;
    private final ReservationRepository reservationRepository;
    private final AuthService authService;
    private final JdbcClient jdbc;
    private final Clock clock;
    private final ZoneId businessZoneId;
    private final long maxAdvanceDays;
    private final long maxPublicNights;
    private final int maxActiveHoldsPerPropertyPhone;
    private final int maxActiveHoldsPerTenantPhone;

    public PublicBookingController(
            PropertyService propertyService,
            PropertyRepository propertyRepository,
            ReservationService reservationService,
            ReservationRepository reservationRepository,
            AuthService authService,
            JdbcClient jdbc,
            Clock clock,
            ZoneId businessZoneId,
            @Value("${villagov.public-booking.max-advance-days:365}") long maxAdvanceDays,
            @Value("${villagov.public-booking.max-nights:14}") long maxPublicNights,
            @Value("${villagov.public-booking.max-active-holds-per-property-phone:1}")
                    int maxActiveHoldsPerPropertyPhone,
            @Value("${villagov.public-booking.max-active-holds-per-tenant-phone:2}")
                    int maxActiveHoldsPerTenantPhone) {
        this.propertyService = propertyService;
        this.propertyRepository = propertyRepository;
        this.reservationService = reservationService;
        this.reservationRepository = reservationRepository;
        this.authService = authService;
        this.jdbc = jdbc;
        this.clock = clock;
        this.businessZoneId = businessZoneId;
        this.maxAdvanceDays = maxAdvanceDays;
        this.maxPublicNights = maxPublicNights;
        this.maxActiveHoldsPerPropertyPhone = maxActiveHoldsPerPropertyPhone;
        this.maxActiveHoldsPerTenantPhone = maxActiveHoldsPerTenantPhone;
    }

    @GetMapping("/properties/{slug}")
    public PublicPropertyView getPublicProperty(
            @PathVariable String slug,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        PropertyWithTenant pwt = propertyService.getActiveBySlugOrThrow(slug);
        PropertyResponse p = pwt.property();
        TenantProfile tenant = authService.getTenantById(pwt.tenantId());

        LocalDate today = LocalDate.ofInstant(clock.instant(), businessZoneId);
        LocalDate start = (from != null) ? from : today;
        LocalDate end = (to != null) ? to : start.plusDays(60);

        AvailabilityResponse avail = propertyService.computeAvailabilityUnchecked(p.id(), start, end);
        List<PublicBlockedRange> blocked = avail.occupiedRanges().stream()
                .map(r -> new PublicBlockedRange(r.checkIn(), r.checkOut()))
                .toList();

        return new PublicPropertyView(
                p.slug(),
                p.name(),
                p.district(),
                p.maxGuests(),
                p.nightlyRateTry(),
                p.depositRatio(),
                p.description(),
                p.coverImageUrl(),
                tenant.name(),
                tenant.whatsappPhone(),
                POLICY_SUMMARY,
                start,
                end,
                blocked,
                avail.availableDates());
    }

    @PostMapping("/properties/{slug}/holds")
    public ResponseEntity<PublicReservationView> createPublicHold(
            @PathVariable String slug,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody PublicCreateHoldRequest request) {
        String last10Digits = normalizePhoneLast10(request.guestPhone());
        Instant now = clock.instant();
        LocalDate today = LocalDate.ofInstant(now, businessZoneId);
        if (request.checkIn().isAfter(today.plusDays(maxAdvanceDays))) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "CHECKIN_TOO_FAR_IN_FUTURE",
                    "Public bookings can be requested at most " + maxAdvanceDays + " days in advance.");
        }
        long nights = ChronoUnit.DAYS.between(request.checkIn(), request.checkOut());
        if (nights > maxPublicNights) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "PUBLIC_STAY_TOO_LONG",
                    "Public hold requests are limited to at most " + maxPublicNights + " nights.");
        }

        PropertyWithTenant pwt = propertyService.getActiveBySlugOrThrow(slug);

        int activeOnProperty = reservationRepository.countActiveHoldsForPropertyByPhone(
                pwt.tenantId(), pwt.property().id(), last10Digits, now);
        if (activeOnProperty >= maxActiveHoldsPerPropertyPhone) {
            throw new ApiException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "ACTIVE_HOLD_LIMIT_REACHED",
                    "You already have an active unpaid hold for this property. Please wait until it expires or contact the host.",
                    60);
        }

        int activeOnTenant = reservationRepository.countActiveHoldsForTenantByPhone(
                pwt.tenantId(), last10Digits, now);
        if (activeOnTenant >= maxActiveHoldsPerTenantPhone) {
            throw new ApiException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "ACTIVE_HOLD_LIMIT_REACHED",
                    "Too many active unpaid holds for this phone number. Please complete payment or wait until existing holds expire.",
                    60);
        }

        CreateHoldRequest internalReq = new CreateHoldRequest(
                pwt.property().id(),
                request.guestName(),
                request.guestPhone(),
                BookingChannel.WEB,
                request.checkIn(),
                request.checkOut(),
                null,
                request.notes());

        HoldOutcome outcome = TenantContext.withTenant(
                pwt.tenantId(), () -> reservationService.createHold(idempotencyKey, internalReq));

        TenantProfile tenant = authService.getTenantById(pwt.tenantId());
        PublicReservationView view = toPublicView(outcome.body(), pwt.property(), tenant);
        return ResponseEntity.status(outcome.httpStatus()).body(view);
    }

    private static String normalizePhoneLast10(String phone) {
        if (phone == null) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_GUEST_PHONE",
                    "A valid phone number with at least 10 digits is required.");
        }
        String digits = phone.replaceAll("[^0-9]", "");
        if (digits.length() < 10) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_GUEST_PHONE",
                    "A valid phone number with at least 10 digits is required.");
        }
        return digits.substring(digits.length() - 10);
    }

    @GetMapping("/reservations/{publicToken}")
    public PublicReservationView getPublicReservation(@PathVariable String publicToken) {
        ReservationWithTenant rwt = reservationRepository.findByPublicToken(publicToken)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND,
                        "RESERVATION_NOT_FOUND",
                        "Reservation share link not found."));
        PropertyResponse prop = propertyRepository.findById(rwt.tenantId(), rwt.reservation().propertyId())
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "PROPERTY_NOT_FOUND", "Property not found."));
        TenantProfile tenant = authService.getTenantById(rwt.tenantId());
        return toPublicView(rwt.reservation(), prop, tenant);
    }

    private PublicReservationView toPublicView(
            ReservationResponse res, PropertyResponse prop, TenantProfile tenant) {
        BigDecimal paid = jdbc.sql("""
                SELECT COALESCE(SUM(
                    CASE WHEN kind = 'REFUND' THEN -amount_try ELSE amount_try END
                ), 0.00)
                  FROM payment_intents
                 WHERE reservation_id = :resId AND status = 'SUCCEEDED'
                """)
                .param("resId", res.id())
                .query(BigDecimal.class)
                .single()
                .setScale(2, RoundingMode.HALF_UP);

        BigDecimal remaining = res.totalAmountTry().subtract(paid).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);

        return new PublicReservationView(
                res.publicToken(),
                res.status().name(),
                prop.slug(),
                prop.name(),
                prop.district(),
                res.guestName(),
                res.checkIn(),
                res.checkOut(),
                res.totalAmountTry(),
                res.depositAmountTry(),
                paid,
                remaining,
                res.holdExpiresAt(),
                tenant.name(),
                tenant.whatsappPhone(),
                tenant.ibanInfo(),
                tenant.accountHolder(),
                POLICY_SUMMARY);
    }
}
