package com.villagov.publicapi;

import com.villagov.auth.TenantContext;
import com.villagov.business.BusinessDtos.BusinessResponse;
import com.villagov.business.BusinessService;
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
import com.villagov.reservation.ReservationStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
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
    private final BusinessService businessService;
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
            BusinessService businessService,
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
        this.businessService = businessService;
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
        BusinessResponse business = businessService.getById(pwt.tenantId(), p.businessId());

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
                business.name(),
                business.whatsappPhone(),
                formatCancellationPolicy(p.depositRatio()),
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
        CreateHoldRequest internalReq = new CreateHoldRequest(
                pwt.property().id(),
                request.guestName(),
                request.guestPhone(),
                BookingChannel.WEB,
                request.checkIn(),
                request.checkOut(),
                null,
                request.notes(),
                null);
        ReservationService.PublicPhoneLimit phoneLimit = new ReservationService.PublicPhoneLimit(
                last10Digits, maxActiveHoldsPerPropertyPhone, maxActiveHoldsPerTenantPhone);

        HoldOutcome outcome = TenantContext.withTenant(
                pwt.tenantId(), () -> reservationService.createHold(idempotencyKey, internalReq, phoneLimit));

        BusinessResponse business = businessService.getById(pwt.tenantId(), pwt.property().businessId());
        PublicReservationView view = toPublicView(outcome.body(), pwt.property(), business);
        return ResponseEntity.status(outcome.httpStatus()).body(view);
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
        BusinessResponse business = businessService.getById(rwt.tenantId(), prop.businessId());
        return toPublicView(rwt.reservation(), prop, business);
    }

    public static String formatCancellationPolicy(BigDecimal ratio) {
        String percent = ratio.multiply(BigDecimal.valueOf(100)).stripTrailingZeros().toPlainString();
        return "Giris tarihine 7 gun ve uzeri kala yapilan iptallerde kesinti uygulanmaz; "
                + "7 gunden az kalan iptallerde min(ilk odeme, toplam x %" + percent + ") tutarinin %50'si kesilir.";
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

    private PublicReservationView toPublicView(
            ReservationResponse res, PropertyResponse prop, BusinessResponse business) {
        boolean overdueHold = res.status() == ReservationStatus.HOLD
                && res.holdExpiresAt() != null
                && !res.holdExpiresAt().isAfter(clock.instant());
        String effectiveStatus = overdueHold ? ReservationStatus.EXPIRED.name() : res.status().name();
        String safeIban = (overdueHold
                || res.status() == ReservationStatus.EXPIRED
                || res.status() == ReservationStatus.CANCELLED)
                ? null
                : business.ibanInfo();
        return new PublicReservationView(
                res.publicToken(),
                effectiveStatus,
                prop.slug(),
                prop.name(),
                prop.district(),
                res.guestName(),
                res.checkIn(),
                res.checkOut(),
                res.totalAmountTry(),
                res.paidAmountTry(),
                res.remainingAmountTry(),
                res.holdExpiresAt(),
                business.name(),
                business.whatsappPhone(),
                safeIban,
                business.accountHolder(),
                formatCancellationPolicy(res.cancelDepositRatio()));
    }
}
