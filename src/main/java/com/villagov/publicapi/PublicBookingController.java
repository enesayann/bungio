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
import java.util.List;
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

    public PublicBookingController(
            PropertyService propertyService,
            PropertyRepository propertyRepository,
            ReservationService reservationService,
            ReservationRepository reservationRepository,
            AuthService authService,
            JdbcClient jdbc,
            Clock clock,
            ZoneId businessZoneId) {
        this.propertyService = propertyService;
        this.propertyRepository = propertyRepository;
        this.reservationService = reservationService;
        this.reservationRepository = reservationRepository;
        this.authService = authService;
        this.jdbc = jdbc;
        this.clock = clock;
        this.businessZoneId = businessZoneId;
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
        PropertyWithTenant pwt = propertyService.getActiveBySlugOrThrow(slug);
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
