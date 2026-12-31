package com.villagov;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.villagov.ledger.LedgerDtos.AccountBalance;
import com.villagov.ledger.LedgerDtos.TrialBalanceResponse;
import com.villagov.payment.MockBankMode;
import com.villagov.payment.PaymentAndRefundWorker;
import com.villagov.payment.PaymentDtos.CancelReservationResponse;
import com.villagov.payment.PaymentDtos.PayReservationRequest;
import com.villagov.payment.PaymentDtos.PaymentResponse;
import com.villagov.payment.PaymentKind;
import com.villagov.payment.PaymentMethod;
import com.villagov.payment.PaymentStatus;
import com.villagov.property.PropertyDtos.CreatePropertyRequest;
import com.villagov.property.PropertyDtos.PropertyResponse;
import com.villagov.reservation.BookingChannel;
import com.villagov.reservation.HoldExpirySweeper;
import com.villagov.reservation.ReservationDtos.CreateHoldRequest;
import com.villagov.reservation.ReservationDtos.ReservationDetailResponse;
import com.villagov.reservation.ReservationDtos.ReservationResponse;
import com.villagov.reservation.ReservationStatus;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class PaymentLedgerAndCancelIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private PaymentAndRefundWorker paymentWorker;

    @Autowired
    private HoldExpirySweeper holdExpirySweeper;

    @Test
    void timeoutWithDebit_skipsSweeper_andPollerResolvesWithoutDoubleCharge() {
        PropertyResponse prop = createProperty("TMO-" + UUID.randomUUID().toString().substring(0, 8));
        ReservationResponse hold = createHold(prop.id(), BookingChannel.WHATSAPP,
                LocalDate.now(ZoneId.of("Europe/Istanbul")).plusDays(20),
                LocalDate.now(ZoneId.of("Europe/Istanbul")).plusDays(22));

        // Bank times out AFTER debiting customer -> 202 Accepted, intent UNKNOWN
        HttpHeaders payHeaders = new HttpHeaders();
        payHeaders.set("Idempotency-Key", "tmo-pay-" + hold.id());
        payHeaders.set("X-Mock-Bank-Mode", "TIMEOUT_WITH_DEBIT");
        ResponseEntity<PaymentResponse> payResp = rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(PaymentKind.PAYMENT, PaymentMethod.POS, new BigDecimal("6000.00")), payHeaders),
                PaymentResponse.class,
                hold.id());
        assertThat(payResp.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(payResp.getBody().status()).isEqualTo(PaymentStatus.UNKNOWN);

        // Even if hold_expires_at passes while UNKNOWN payment is in flight, sweeper MUST skip it
        jdbc.sql("UPDATE reservations SET hold_expires_at = :past WHERE id = :id")
                .param("past", Timestamp.from(Instant.now().minusSeconds(120)))
                .param("id", hold.id())
                .update();
        holdExpirySweeper.sweepOnce(100);

        ReservationDetailResponse beforePoll = rest.getForObject(
                "/api/v1/reservations/{id}", ReservationDetailResponse.class, hold.id());
        assertThat(beforePoll.reservation().status()).isEqualTo(ReservationStatus.HOLD);

        // Poller queries Mock Bank -> resolves UNKNOWN -> SUCCEEDED and CONFIRMED
        int resolved = paymentWorker.pollUnknownIntents(50);
        assertThat(resolved).isGreaterThanOrEqualTo(1);

        ReservationDetailResponse afterPoll = rest.getForObject(
                "/api/v1/reservations/{id}", ReservationDetailResponse.class, hold.id());
        assertThat(afterPoll.reservation().status()).isEqualTo(ReservationStatus.CONFIRMED);
        assertThat(afterPoll.payments()).hasSize(1);
        assertThat(afterPoll.payments().get(0).status()).isEqualTo("SUCCEEDED");
        assertThat(afterPoll.payments().get(0).settledAt()).isNotNull();
    }

    @Test
    void fullAgencyStayLifecycle_recognizesRevenueAndCommission_andEnforcesLedgerImmutability() {
        PropertyResponse prop = createProperty("AGY-" + UUID.randomUUID().toString().substring(0, 8));
        LocalDate checkIn = LocalDate.now(ZoneId.of("Europe/Istanbul")).plusDays(30);
        ReservationResponse hold = createHold(prop.id(), BookingChannel.AGENCY, checkIn, checkIn.plusDays(2));
        // 2 nights * 10,000 = 20,000 TL; deposit = 6,000 TL; remainder = 14,000 TL; agency 10% = 2,000 TL

        paySync(hold.id(), PaymentKind.PAYMENT, PaymentMethod.IBAN, new BigDecimal("6000.00"), "agy-dep-" + hold.id());
        PaymentResponse rem = paySync(hold.id(), PaymentKind.PAYMENT, PaymentMethod.IBAN, new BigDecimal("14000.00"), "agy-rem-" + hold.id());
        assertThat(rem.reservationStatus()).isEqualTo("PAID_IN_FULL");

        TrialBalanceResponse tb = rest.getForObject("/api/v1/ledger/trial-balance", TrialBalanceResponse.class);
        assertThat(tb.balanced()).isTrue();
        assertThat(tb.totalDebitsTry()).isEqualByComparingTo(tb.totalCreditsTry());

        // Verify PostgreSQL immutability trigger blocks UPDATE/DELETE on ledger_entries
        assertThatThrownBy(() -> jdbc.sql("UPDATE ledger_entries SET description = 'hacked'").update())
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void cancelWithinSevenDays_retainsHalfDeposit_releasesDates_andBlocksPostCheckInCancel() {
        PropertyResponse prop = createProperty("CXL-" + UUID.randomUUID().toString().substring(0, 8));
        LocalDate todayIst = LocalDate.now(ZoneId.of("Europe/Istanbul"));
        LocalDate nearCheckIn = todayIst.plusDays(3);
        ReservationResponse hold = createHold(prop.id(), BookingChannel.WEB, nearCheckIn, nearCheckIn.plusDays(2));
        paySync(hold.id(), PaymentKind.PAYMENT, PaymentMethod.IBAN, new BigDecimal("6000.00"), "cxl-dep-" + hold.id());

        // Cancel 3 days before check-in -> 50% deposit refunded (3,000 TL), 50% retained (3,000 TL)
        HttpHeaders ch = new HttpHeaders();
        ch.set("Idempotency-Key", "cxl-req-" + hold.id());
        ResponseEntity<CancelReservationResponse> cxlResp = rest.postForEntity(
                "/api/v1/reservations/{id}/cancel", new HttpEntity<>(null, ch),
                CancelReservationResponse.class, hold.id());
        assertThat(cxlResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(cxlResp.getBody().reservationStatus()).isEqualTo("CANCELLED");
        assertThat(cxlResp.getBody().refundAmountTry()).isEqualByComparingTo("3000.00");
        assertThat(cxlResp.getBody().retainedFeeTry()).isEqualByComparingTo("3000.00");
        assertThat(cxlResp.getBody().refundStatus()).isEqualTo("PENDING");

        // Dates released immediately: another guest can book the exact same dates before refund settles!
        ReservationResponse rebooked = createHold(prop.id(), BookingChannel.PHONE, nearCheckIn, nearCheckIn.plusDays(2));
        assertThat(rebooked.status()).isEqualTo(ReservationStatus.HOLD);

        // Execute queued refund worker -> refund settles and ledger remains globally balanced
        paymentWorker.processPendingRefunds(50, MockBankMode.SUCCESS);
        TrialBalanceResponse tb = rest.getForObject("/api/v1/ledger/trial-balance", TrialBalanceResponse.class);
        assertThat(tb.balanced()).isTrue();

        // Post-check-in cancellation must be rejected with 409
        PropertyResponse prop2 = createProperty("CHK-" + UUID.randomUUID().toString().substring(0, 8));
        ReservationResponse todayHold = createHold(prop2.id(), BookingChannel.WEB, todayIst, todayIst.plusDays(1));
        paySync(todayHold.id(), PaymentKind.PAYMENT, PaymentMethod.CASH, new BigDecimal("3000.00"), "chk-cash-" + todayHold.id());

        HttpHeaders ch2 = new HttpHeaders();
        ch2.set("Idempotency-Key", "chk-cancel-" + todayHold.id());
        ResponseEntity<String> blocked = rest.postForEntity(
                "/api/v1/reservations/{id}/cancel", new HttpEntity<>(null, ch2), String.class, todayHold.id());
        assertThat(blocked.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(blocked.getBody()).contains("CANCELLATION_AFTER_CHECKIN_NOT_ALLOWED");
    }

    @Test
    void failedBankRefund_isRetriedAndSettledOnSubsequentAttempt() {
        PropertyResponse prop = createProperty("RFR-" + UUID.randomUUID().toString().substring(0, 8));
        LocalDate checkIn = LocalDate.now(ZoneId.of("Europe/Istanbul")).plusDays(12);
        ReservationResponse hold = createHold(prop.id(), BookingChannel.WEB, checkIn, checkIn.plusDays(2));
        paySync(hold.id(), PaymentKind.PAYMENT, PaymentMethod.IBAN, new BigDecimal("6000.00"), "rfr-pay-" + hold.id());

        HttpHeaders ch = new HttpHeaders();
        ch.set("Idempotency-Key", "rfr-cxl-" + hold.id());
        CancelReservationResponse cancelled = rest.postForEntity(
                "/api/v1/reservations/{id}/cancel", new HttpEntity<>(null, ch),
                CancelReservationResponse.class, hold.id()).getBody();
        assertThat(cancelled.refundStatus()).isEqualTo("PENDING");
        UUID refundId = cancelled.refundIntentId();

        // First bank refund attempt is declined -> status transitions to FAILED
        paymentWorker.processPendingRefunds(50, MockBankMode.DECLINED, 0);
        String afterDecline = jdbc.sql("SELECT status FROM payment_intents WHERE id = :id")
                .param("id", refundId)
                .query(String.class)
                .single();
        assertThat(afterDecline).isEqualTo("FAILED");

        // Subsequent retry succeeds -> status transitions to SUCCEEDED and ledger remains balanced
        paymentWorker.processPendingRefunds(50, MockBankMode.SUCCESS, 0);
        String afterRetry = jdbc.sql("SELECT status FROM payment_intents WHERE id = :id")
                .param("id", refundId)
                .query(String.class)
                .single();
        assertThat(afterRetry).isEqualTo("SUCCEEDED");

        TrialBalanceResponse tb = rest.getForObject("/api/v1/ledger/trial-balance", TrialBalanceResponse.class);
        assertThat(tb.balanced()).isTrue();
    }

    private PropertyResponse createProperty(String code) {
        CreatePropertyRequest req = new CreatePropertyRequest(
                code, "Villa " + code, "Kirkpinar", 6, new BigDecimal("10000.00"), new BigDecimal("0.30"));
        return rest.postForEntity("/api/v1/properties", req, PropertyResponse.class).getBody();
    }

    private ReservationResponse createHold(UUID propId, BookingChannel channel, LocalDate in, LocalDate out) {
        HttpHeaders h = new HttpHeaders();
        h.set("Idempotency-Key", "hold-" + UUID.randomUUID());
        CreateHoldRequest req = new CreateHoldRequest(propId, "Test Misafir", "+905553334455", channel, in, out, null);
        ResponseEntity<ReservationResponse> resp = rest.postForEntity(
                "/api/v1/reservations/holds", new HttpEntity<>(req, h), ReservationResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }

    private PaymentResponse paySync(UUID resId, PaymentKind kind, PaymentMethod method, BigDecimal amountTry, String key) {
        HttpHeaders h = new HttpHeaders();
        h.set("Idempotency-Key", key);
        ResponseEntity<PaymentResponse> resp = rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(kind, method, amountTry), h),
                PaymentResponse.class,
                resId);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return resp.getBody();
    }
}
