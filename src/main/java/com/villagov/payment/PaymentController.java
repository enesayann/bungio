package com.villagov.payment;

import com.villagov.payment.PaymentDtos.CancelPreviewResponse;
import com.villagov.payment.PaymentDtos.CancelReservationRequest;
import com.villagov.payment.PaymentDtos.CancelReservationResponse;
import com.villagov.payment.PaymentDtos.PayReservationRequest;
import com.villagov.payment.PaymentDtos.PaymentResponse;
import com.villagov.payment.PaymentDtos.ReversePaymentRequest;
import com.villagov.payment.PaymentService.PaymentOutcome;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/reservations")
public class PaymentController {

    private final PaymentService paymentService;
    private final CancelService cancelService;

    public PaymentController(PaymentService paymentService, CancelService cancelService) {
        this.paymentService = paymentService;
        this.cancelService = cancelService;
    }

    @PostMapping("/{id}/payments")
    public ResponseEntity<PaymentResponse> pay(
            @PathVariable UUID id,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader(value = "X-Mock-Bank-Mode", required = false) String mockBankModeHeader,
            @Valid @RequestBody PayReservationRequest request) {
        PaymentOutcome outcome = paymentService.pay(
                id, idempotencyKey, request, MockBankMode.fromHeader(mockBankModeHeader));
        return ResponseEntity.status(outcome.httpStatus()).body(outcome.body());
    }

    @GetMapping("/{id}/cancel-preview")
    public CancelPreviewResponse cancelPreview(@PathVariable UUID id) {
        return cancelService.preview(id);
    }

    @PostMapping("/{id}/cancel")
    public CancelReservationResponse cancel(
            @PathVariable UUID id,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody(required = false) CancelReservationRequest request) {
        return cancelService.cancel(id, idempotencyKey, request);
    }

    @PostMapping("/{id}/payments/{paymentId}/reverse")
    public PaymentResponse reversePayment(
            @PathVariable UUID id,
            @PathVariable UUID paymentId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody(required = false) ReversePaymentRequest request) {
        return paymentService.reversePayment(
                id, paymentId, idempotencyKey, request != null ? request.reason() : null);
    }
}
