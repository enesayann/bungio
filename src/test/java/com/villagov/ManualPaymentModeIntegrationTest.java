package com.villagov;

import static org.assertj.core.api.Assertions.assertThat;

import com.villagov.ledger.LedgerDtos.JournalEntryResponse;
import com.villagov.ledger.LedgerDtos.JournalLineView;
import com.villagov.payment.PaymentDtos.CancelReservationResponse;
import com.villagov.payment.PaymentDtos.PayReservationRequest;
import com.villagov.payment.PaymentDtos.PaymentResponse;
import com.villagov.payment.PaymentKind;
import com.villagov.payment.PaymentMethod;
import com.villagov.payment.PaymentStatus;
import com.villagov.property.PropertyDtos.CreatePropertyRequest;
import com.villagov.property.PropertyDtos.PropertyResponse;
import com.villagov.reservation.BookingChannel;
import com.villagov.reservation.ReservationDtos.CreateHoldRequest;
import com.villagov.reservation.ReservationDtos.ReservationDetailResponse;
import com.villagov.reservation.ReservationDtos.ReservationResponse;
import com.villagov.reservation.ReservationStatus;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = "villagov.payment.bank-gateway-enabled=false")
class ManualPaymentModeIntegrationTest extends AbstractIntegrationTest {

    private static final ZoneId ISTANBUL = ZoneId.of("Europe/Istanbul");

    @Autowired
    private Environment environment;

    @Test
    void manualMode_ibanAndPosSettleImmediately_ignoringMockBankTimeoutAndDecline() {
        assertThat(environment.getProperty("villagov.payment.bank-gateway-enabled")).isEqualTo("false");

        PropertyResponse prop = createProperty("MAN-" + UUID.randomUUID().toString().substring(0, 8));
        LocalDate checkIn = LocalDate.now(ISTANBUL).plusDays(15);
        ReservationResponse hold = createHold(prop.id(), checkIn, checkIn.plusDays(2), new BigDecimal("10000.00"));

        // 1. IBAN payment with TIMEOUT header still settles immediately (200 OK, SUCCEEDED, providerTxId=null)
        HttpHeaders ibanHeaders = new HttpHeaders();
        ibanHeaders.set("Idempotency-Key", "man-iban-" + UUID.randomUUID());
        ibanHeaders.set("X-Mock-Bank-Mode", "TIMEOUT_WITH_DEBIT");
        ResponseEntity<PaymentResponse> ibanResp = rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(PaymentMethod.IBAN, new BigDecimal("4000.00")), ibanHeaders),
                PaymentResponse.class,
                hold.id());
        assertThat(ibanResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ibanResp.getBody()).isNotNull();
        assertThat(ibanResp.getBody().status()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(ibanResp.getBody().method()).isEqualTo(PaymentMethod.IBAN);
        assertThat(ibanResp.getBody().providerTxId()).isNull();
        assertThat(ibanResp.getBody().reservationStatus()).isEqualTo(ReservationStatus.CONFIRMED.name());

        // 2. POS payment with DECLINED header still settles immediately and completes full payment
        HttpHeaders posHeaders = new HttpHeaders();
        posHeaders.set("Idempotency-Key", "man-pos-" + UUID.randomUUID());
        posHeaders.set("X-Mock-Bank-Mode", "DECLINED");
        ResponseEntity<PaymentResponse> posResp = rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(PaymentMethod.POS, new BigDecimal("6000.00")), posHeaders),
                PaymentResponse.class,
                hold.id());
        assertThat(posResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(posResp.getBody()).isNotNull();
        assertThat(posResp.getBody().status()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(posResp.getBody().method()).isEqualTo(PaymentMethod.POS);
        assertThat(posResp.getBody().providerTxId()).isNull();
        assertThat(posResp.getBody().reservationStatus()).isEqualTo(ReservationStatus.PAID_IN_FULL.name());

        // 3. Both payments posted balanced ledger entries debiting BANK_CLEARING
        JournalEntryResponse[] entries = rest.getForObject(
                "/api/v1/ledger/entries?limit=50", JournalEntryResponse[].class);
        assertThat(entries).isNotNull();
        for (UUID intentId : List.of(ibanResp.getBody().paymentIntentId(), posResp.getBody().paymentIntentId())) {
            JournalEntryResponse entry = java.util.Arrays.stream(entries)
                    .filter(e -> "PAYMENT_RECEIPT".equals(e.referenceType()) && intentId.equals(e.referenceId()))
                    .findFirst()
                    .orElseThrow();
            assertThat(entry.lines())
                    .extracting(JournalLineView::accountCode)
                    .containsExactlyInAnyOrder("BANK_CLEARING", "DEPOSIT_LIABILITY");
            BigDecimal debits = entry.lines().stream()
                    .map(JournalLineView::debitTry)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal credits = entry.lines().stream()
                    .map(JournalLineView::creditTry)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            assertThat(debits).isEqualByComparingTo(credits);
        }
    }

    @Test
    void manualMode_cancellingIbanPaidReservation_settlesRefundImmediatelyAndCreditsBankClearing() {
        assertThat(environment.getProperty("villagov.payment.bank-gateway-enabled")).isEqualTo("false");

        PropertyResponse prop = createProperty("MANC-" + UUID.randomUUID().toString().substring(0, 8));
        LocalDate checkIn = LocalDate.now(ISTANBUL).plusDays(20);
        ReservationResponse hold = createHold(prop.id(), checkIn, checkIn.plusDays(2), new BigDecimal("8000.00"));

        HttpHeaders payHeaders = new HttpHeaders();
        payHeaders.set("Idempotency-Key", "manc-pay-" + UUID.randomUUID());
        ResponseEntity<PaymentResponse> paid = rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(PaymentMethod.IBAN, new BigDecimal("3000.00")), payHeaders),
                PaymentResponse.class,
                hold.id());
        assertThat(paid.getStatusCode()).isEqualTo(HttpStatus.OK);

        HttpHeaders cancelHeaders = new HttpHeaders();
        cancelHeaders.set("Idempotency-Key", "manc-cancel-" + UUID.randomUUID());
        ResponseEntity<CancelReservationResponse> cancelled = rest.postForEntity(
                "/api/v1/reservations/{id}/cancel",
                new HttpEntity<>(null, cancelHeaders),
                CancelReservationResponse.class,
                hold.id());
        assertThat(cancelled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(cancelled.getBody()).isNotNull();
        assertThat(cancelled.getBody().reservationStatus()).isEqualTo(ReservationStatus.CANCELLED.name());
        assertThat(cancelled.getBody().refundStatus()).isEqualTo(PaymentStatus.SUCCEEDED.name());
        assertThat(cancelled.getBody().refundIntentId()).isNotNull();

        ReservationDetailResponse detail = rest.getForObject(
                "/api/v1/reservations/{id}", ReservationDetailResponse.class, hold.id());
        var refund = detail.payments().stream()
                .filter(p -> PaymentKind.REFUND.name().equals(p.kind()))
                .findFirst()
                .orElseThrow();
        assertThat(refund.status()).isEqualTo(PaymentStatus.SUCCEEDED.name());
        assertThat(refund.method()).isEqualTo(PaymentMethod.IBAN.name());
        assertThat(refund.providerTxId()).isNull();

        JournalEntryResponse[] entries = rest.getForObject(
                "/api/v1/ledger/entries?limit=50", JournalEntryResponse[].class);
        JournalEntryResponse refundEntry = java.util.Arrays.stream(entries)
                .filter(e -> "REFUND_SETTLEMENT".equals(e.referenceType())
                        && refund.id().equals(e.referenceId()))
                .findFirst()
                .orElseThrow();
        assertThat(refundEntry.lines())
                .anySatisfy(line -> {
                    assertThat(line.accountCode()).isEqualTo("BANK_CLEARING");
                    assertThat(line.creditTry()).isEqualByComparingTo("3000.00");
                })
                .anySatisfy(line -> {
                    assertThat(line.accountCode()).isEqualTo("DEPOSIT_LIABILITY");
                    assertThat(line.debitTry()).isEqualByComparingTo("3000.00");
                });
    }

    private PropertyResponse createProperty(String code) {
        CreatePropertyRequest req = new CreatePropertyRequest(
                code, "Villa " + code, "Sapanca", 4, new BigDecimal("5000.00"), new BigDecimal("0.30"));
        ResponseEntity<PropertyResponse> resp = rest.postForEntity("/api/v1/properties", req, PropertyResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }

    private ReservationResponse createHold(UUID propId, LocalDate in, LocalDate out, BigDecimal total) {
        HttpHeaders h = new HttpHeaders();
        h.set("Idempotency-Key", "man-hold-" + UUID.randomUUID());
        CreateHoldRequest req = new CreateHoldRequest(
                propId, "Manuel Misafir", "+905551234567", BookingChannel.WHATSAPP, in, out, null, null, total);
        ResponseEntity<ReservationResponse> resp = rest.postForEntity(
                "/api/v1/reservations/holds", new HttpEntity<>(req, h), ReservationResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }
}
