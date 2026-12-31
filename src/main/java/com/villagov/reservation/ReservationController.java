package com.villagov.reservation;

import com.villagov.reservation.ReservationDtos.CreateHoldRequest;
import com.villagov.reservation.ReservationDtos.ExtendHoldRequest;
import com.villagov.reservation.ReservationDtos.MoveOptionsResponse;
import com.villagov.reservation.ReservationDtos.MoveReservationRequest;
import com.villagov.reservation.ReservationDtos.RescheduleReservationRequest;
import com.villagov.reservation.ReservationDtos.ReservationDetailResponse;
import com.villagov.reservation.ReservationDtos.ReservationResponse;
import com.villagov.reservation.ReservationDtos.UpdateReservationNotesRequest;
import com.villagov.reservation.ReservationDtos.UpdateReservationTotalRequest;
import com.villagov.reservation.ReservationService.HoldOutcome;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/reservations")
public class ReservationController {

    private final ReservationService reservationService;

    public ReservationController(ReservationService reservationService) {
        this.reservationService = reservationService;
    }

    @GetMapping
    public List<ReservationResponse> list(
            @RequestParam(required = false) UUID propertyId,
            @RequestParam(required = false) ReservationStatus status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "100") int limit) {
        return reservationService.list(propertyId, status, from, to, q, limit);
    }

    @PostMapping("/holds")
    public ResponseEntity<ReservationResponse> createHold(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody CreateHoldRequest request) {
        HoldOutcome outcome = reservationService.createHold(idempotencyKey, request);
        return ResponseEntity.status(outcome.httpStatus()).body(outcome.body());
    }

    @GetMapping("/{id}")
    public ReservationDetailResponse getReservation(@PathVariable UUID id) {
        return reservationService.getDetail(id);
    }

    @PatchMapping("/{id}/notes")
    public ReservationResponse updateNotes(
            @PathVariable UUID id, @Valid @RequestBody UpdateReservationNotesRequest request) {
        return reservationService.updateNotes(id, request.notes());
    }

    @PatchMapping("/{id}/total")
    public ReservationResponse updateTotal(
            @PathVariable UUID id, @Valid @RequestBody UpdateReservationTotalRequest request) {
        return reservationService.updateTotal(id, request.totalAmountTry());
    }

    @PostMapping("/{id}/release-hold")
    public ReservationResponse releaseHold(@PathVariable UUID id) {
        return reservationService.releaseHold(id);
    }

    @PostMapping("/{id}/extend-hold")
    public ReservationResponse extendHold(
            @PathVariable UUID id, @Valid @RequestBody(required = false) ExtendHoldRequest request) {
        return reservationService.extendHold(id, request != null ? request.extendMinutes() : null);
    }

    @GetMapping("/{id}/move-options")
    public MoveOptionsResponse moveOptions(@PathVariable UUID id) {
        return reservationService.getMoveOptions(id);
    }

    @PostMapping("/{id}/move")
    public ReservationResponse move(
            @PathVariable UUID id,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody MoveReservationRequest request) {
        return reservationService.move(id, idempotencyKey, request.targetPropertyId());
    }

    @PostMapping("/{id}/reschedule")
    public ReservationResponse reschedule(
            @PathVariable UUID id,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody RescheduleReservationRequest request) {
        return reservationService.reschedule(id, idempotencyKey, request);
    }
}
