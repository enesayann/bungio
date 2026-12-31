package com.villagov.calendar;

import com.villagov.auth.TenantContext;
import com.villagov.block.BlockDtos.BlockResponse;
import com.villagov.block.BlockRepository;
import com.villagov.business.BusinessService;
import com.villagov.common.ApiException;
import com.villagov.property.PropertyDtos.PropertyResponse;
import com.villagov.property.PropertyService;
import com.villagov.reservation.ReservationDtos.ReservationResponse;
import com.villagov.reservation.ReservationRepository;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/calendar")
public class CalendarController {

    public record CalendarResponse(
            LocalDate from,
            LocalDate to,
            UUID businessId,
            List<PropertyResponse> properties,
            List<ReservationResponse> reservations,
            List<BlockResponse> blocks) {

        public CalendarResponse(
                LocalDate from,
                LocalDate to,
                UUID businessId,
                List<PropertyResponse> properties,
                List<ReservationResponse> reservations) {
            this(from, to, businessId, properties, reservations, List.of());
        }
    }

    private final BusinessService businessService;
    private final PropertyService propertyService;
    private final ReservationRepository reservationRepository;
    private final BlockRepository blockRepository;

    public CalendarController(
            BusinessService businessService,
            PropertyService propertyService,
            ReservationRepository reservationRepository,
            BlockRepository blockRepository) {
        this.businessService = businessService;
        this.propertyService = propertyService;
        this.reservationRepository = reservationRepository;
        this.blockRepository = blockRepository;
    }

    @GetMapping
    public CalendarResponse calendar(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) UUID businessId) {
        long days = ChronoUnit.DAYS.between(from, to);
        if (days < 1 || days > 62) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_DATE_RANGE",
                    "'to' must be after 'from' and span at most 62 days.");
        }
        UUID tenantId = TenantContext.requireTenantId();
        if (businessId != null) {
            businessService.requireBelongsToTenant(tenantId, businessId);
        }
        List<ReservationResponse> reservations =
                reservationRepository.findActiveOverlappingForCalendar(tenantId, from, to, businessId);
        List<BlockResponse> blocks =
                blockRepository.findOverlappingForCalendar(tenantId, from, to, businessId);
        java.util.Set<UUID> reservedPropertyIds = reservations.stream()
                .map(ReservationResponse::propertyId)
                .collect(java.util.stream.Collectors.toSet());
        blocks.forEach(b -> reservedPropertyIds.add(b.propertyId()));
        List<PropertyResponse> properties = propertyService.list(false, businessId).stream()
                .filter(p -> p.active() || reservedPropertyIds.contains(p.id()))
                .toList();
        return new CalendarResponse(from, to, businessId, properties, reservations, blocks);
    }
}
