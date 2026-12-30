package com.villagov;

import static org.assertj.core.api.Assertions.assertThat;

import com.villagov.ledger.LedgerDtos.AccountBalance;
import com.villagov.ledger.LedgerDtos.TrialBalanceResponse;
import com.villagov.payment.MockBankMode;
import com.villagov.payment.PaymentAndRefundWorker;
import com.villagov.payment.PaymentDtos.CancelPreviewResponse;
import com.villagov.payment.PaymentDtos.CancelReservationRequest;
import com.villagov.payment.PaymentDtos.CancelReservationResponse;
import com.villagov.payment.PaymentDtos.PayReservationRequest;
import com.villagov.payment.PaymentDtos.PaymentResponse;
import com.villagov.payment.PaymentKind;
import com.villagov.payment.PaymentMethod;
import com.villagov.payment.PaymentStatus;
import com.villagov.property.PropertyDtos.CreatePropertyRequest;
import com.villagov.property.PropertyDtos.PropertyResponse;
import com.villagov.publicapi.PublicBookingController.PublicCreateHoldRequest;
import com.villagov.publicapi.PublicBookingController.PublicPropertyView;
import com.villagov.publicapi.PublicBookingController.PublicReservationView;
import com.villagov.reservation.BookingChannel;
import com.villagov.reservation.HoldExpirySweeper;
import com.villagov.reservation.ReservationDtos.CreateHoldRequest;
import com.villagov.reservation.ReservationDtos.ReservationDetailResponse;
import com.villagov.reservation.ReservationDtos.ReservationResponse;
import com.villagov.reservation.ReservationDtos.UpdateReservationTotalRequest;
import com.villagov.reservation.ReservationStatus;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class FlexiblePaymentIntegrationTest extends AbstractIntegrationTest {

    private static final ZoneId ISTANBUL = ZoneId.of("Europe/Istanbul");

    @Autowired
    private PaymentAndRefundWorker paymentWorker;

    @Autowired
    private HoldExpirySweeper holdExpirySweeper;

    @Test
    void threePartMixedPayments_transitionHoldToConfirmedToPaidInFull_andZeroDepositLiability() {
        Map<String, BigDecimal> before = netBalancesByCode();
        PropertyResponse prop = createProperty("FLX3-" + shortId(), "10000.00", "0.30");
        LocalDate checkIn = LocalDate.now(ISTANBUL).plusDays(20);
        // 2 nights * 10,000 = 20,000.00 TL
        ReservationResponse hold = createHold(prop.id(), checkIn, checkIn.plusDays(2), null);
        assertThat(hold.totalAmountTry()).isEqualByComparingTo("20000.00");
        assertThat(hold.paidAmountTry()).isEqualByComparingTo("0.00");
        assertThat(hold.remainingAmountTry()).isEqualByComparingTo("20000.00");
        assertThat(hold.cancelDepositRatio()).isEqualByComparingTo("0.30");

        // Legacy deposit_amount_try column must stay NULL for new holds
        BigDecimal legacyDepositCol = jdbc.sql("SELECT deposit_amount_try FROM reservations WHERE id = :id")
                .param("id", hold.id())
                .query(BigDecimal.class)
                .optional()
                .orElse(null);
        assertThat(legacyDepositCol).isNull();

        // Payment 1: 3,000 IBAN -> HOLD -> CONFIRMED
        PaymentResponse p1 = pay(hold.id(), PaymentMethod.IBAN, "3000.00", null, "p1-" + hold.id()).getBody();
        assertThat(p1.kind()).isEqualTo(PaymentKind.PAYMENT);
        assertThat(p1.reservationStatus()).isEqualTo("CONFIRMED");

        // Payment 2: 5,000 CASH -> stays CONFIRMED
        PaymentResponse p2 = pay(hold.id(), PaymentMethod.CASH, "5000.00", null, "p2-" + hold.id()).getBody();
        assertThat(p2.kind()).isEqualTo(PaymentKind.PAYMENT);
        assertThat(p2.reservationStatus()).isEqualTo("CONFIRMED");

        // Payment 3: 12,000 POS -> CONFIRMED -> PAID_IN_FULL + REVENUE_RECOGNITION
        PaymentResponse p3 = pay(hold.id(), PaymentMethod.POS, "12000.00", null, "p3-" + hold.id()).getBody();
        assertThat(p3.kind()).isEqualTo(PaymentKind.PAYMENT);
        assertThat(p3.reservationStatus()).isEqualTo("PAID_IN_FULL");

        ReservationDetailResponse detail = rest.getForObject(
                "/api/v1/reservations/{id}", ReservationDetailResponse.class, hold.id());
        assertThat(detail.reservation().paidAmountTry()).isEqualByComparingTo("20000.00");
        assertThat(detail.reservation().remainingAmountTry()).isEqualByComparingTo("0.00");
        assertThat(detail.payments()).hasSize(3);

        Integer receiptEntries = jdbc.sql("""
                SELECT COUNT(*) FROM ledger_entries
                 WHERE reference_type = 'PAYMENT_RECEIPT'
                   AND reference_id IN (SELECT id FROM payment_intents WHERE reservation_id = :resId)
                """)
                .param("resId", hold.id())
                .query(Integer.class)
                .single();
        assertThat(receiptEntries).isEqualTo(3);

        Integer revEntries = jdbc.sql("""
                SELECT COUNT(*) FROM ledger_entries
                 WHERE reference_type = 'REVENUE_RECOGNITION' AND reference_id = :resId
                """)
                .param("resId", hold.id())
                .query(Integer.class)
                .single();
        assertThat(revEntries).isEqualTo(1);

        Map<String, BigDecimal> after = netBalancesByCode();
        assertThat(after.get("DEPOSIT_LIABILITY").subtract(before.get("DEPOSIT_LIABILITY")))
                .isEqualByComparingTo("0.00");
        assertThat(after.get("BOOKING_REVENUE").subtract(before.get("BOOKING_REVENUE")))
                .isEqualByComparingTo("20000.00");
        assertThat(after.get("BANK_CLEARING").subtract(before.get("BANK_CLEARING")))
                .isEqualByComparingTo("15000.00");
        assertThat(after.get("CASH_ON_HAND").subtract(before.get("CASH_ON_HAND")))
                .isEqualByComparingTo("5000.00");
    }

    @Test
    void singleFullPayment_movesDirectlyToPaidInFull_andCancelRefundDebitsBookingRevenue() {
        Map<String, BigDecimal> before = netBalancesByCode();
        PropertyResponse prop = createProperty("FLXS-" + shortId(), "10000.00", "0.30");
        LocalDate checkIn = LocalDate.now(ISTANBUL).plusDays(14);
        ReservationResponse hold = createHold(prop.id(), checkIn, checkIn.plusDays(2), null);

        // Single 20,000 IBAN payment -> HOLD -> PAID_IN_FULL
        ResponseEntity<PaymentResponse> paidResp = pay(
                hold.id(), PaymentMethod.IBAN, "20000.00", null, "full-" + hold.id());
        assertThat(paidResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(paidResp.getBody().reservationStatus()).isEqualTo("PAID_IN_FULL");

        // Cancel >= 7 days before check-in -> full refund of 20,000 from BOOKING_REVENUE
        HttpHeaders ch = new HttpHeaders();
        ch.set("Idempotency-Key", "full-cxl-" + hold.id());
        CancelReservationResponse cxl = rest.postForEntity(
                "/api/v1/reservations/{id}/cancel",
                new HttpEntity<>(null, ch),
                CancelReservationResponse.class,
                hold.id()).getBody();
        assertThat(cxl.refundAmountTry()).isEqualByComparingTo("20000.00");
        assertThat(cxl.retainedFeeTry()).isEqualByComparingTo("0.00");
        assertThat(cxl.refundStatus()).isEqualTo("PENDING");

        paymentWorker.processPendingRefunds(50, MockBankMode.SUCCESS);

        String debitAccount = jdbc.sql("""
                SELECT a.code
                  FROM ledger_entries e
                  JOIN ledger_lines l ON l.entry_id = e.id
                  JOIN ledger_accounts a ON a.id = l.account_id
                 WHERE e.reference_type = 'REFUND_SETTLEMENT'
                   AND e.reference_id = :refId
                   AND l.debit_try > 0
                """)
                .param("refId", cxl.refundIntentId())
                .query(String.class)
                .single();
        assertThat(debitAccount).isEqualTo("BOOKING_REVENUE");

        Map<String, BigDecimal> after = netBalancesByCode();
        assertThat(after.get("BOOKING_REVENUE").subtract(before.get("BOOKING_REVENUE")))
                .isEqualByComparingTo("0.00");
        assertThat(after.get("BANK_CLEARING").subtract(before.get("BANK_CLEARING")))
                .isEqualByComparingTo("0.00");
        assertThat(after.get("DEPOSIT_LIABILITY").subtract(before.get("DEPOSIT_LIABILITY")))
                .isEqualByComparingTo("0.00");
    }

    @Test
    void overpaymentRejected_concurrentPaymentsCannotExceedTotal_andCashBlockedWhileBankInFlight()
            throws Exception {
        PropertyResponse prop = createProperty("FLXR-" + shortId(), "5000.00", "0.30");
        LocalDate checkIn = LocalDate.now(ISTANBUL).plusDays(15);
        // Total = 10,000.00 TL
        ReservationResponse hold = createHold(prop.id(), checkIn, checkIn.plusDays(2), null);

        // Overpayment (> remaining) returns 422
        ResponseEntity<String> over = payRaw(hold.id(), PaymentMethod.CASH, "10000.01", null, "over-" + hold.id());
        assertThat(over.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(over.getBody()).contains("PAYMENT_EXCEEDS_REMAINING");

        // Concurrent 2 payments of 6,000 each on a 10,000 total -> exactly 1 succeeds, 1 rejected (422/409)
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            final int idx = i;
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                return payRaw(hold.id(), PaymentMethod.CASH, "6000.00", null, "race-" + idx + "-" + hold.id())
                        .getStatusCode()
                        .value();
            }));
        }
        ready.await();
        start.countDown();
        int ok = 0;
        int rejected = 0;
        for (Future<Integer> f : futures) {
            int code = f.get();
            if (code == 200) {
                ok++;
            } else if (code == 409 || code == 422) {
                rejected++;
            }
        }
        pool.shutdown();
        assertThat(ok).isEqualTo(1);
        assertThat(rejected).isEqualTo(1);

        // Remaining is 4,000.00; send bank TIMEOUT payment for 2,000.00 -> UNKNOWN (202)
        ResponseEntity<PaymentResponse> unknownResp = pay(
                hold.id(), PaymentMethod.POS, "2000.00", "TIMEOUT_WITH_DEBIT", "tmo-" + hold.id());
        assertThat(unknownResp.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(unknownResp.getBody().status()).isEqualTo(PaymentStatus.UNKNOWN);

        // Cash payment while bank payment is UNKNOWN MUST fail with 409 PAYMENT_IN_FLIGHT
        ResponseEntity<String> cashBlocked = payRaw(
                hold.id(), PaymentMethod.CASH, "2000.00", null, "cash-blocked-" + hold.id());
        assertThat(cashBlocked.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(cashBlocked.getBody()).contains("PAYMENT_IN_FLIGHT");

        // Same Idempotency-Key replays 202 without creating a second payment row
        ResponseEntity<PaymentResponse> replay = pay(
                hold.id(), PaymentMethod.POS, "2000.00", "TIMEOUT_WITH_DEBIT", "tmo-" + hold.id());
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(replay.getBody().paymentIntentId()).isEqualTo(unknownResp.getBody().paymentIntentId());

        // Worker resolves UNKNOWN -> SUCCEEDED
        paymentWorker.pollUnknownIntents(50);
        ReservationDetailResponse afterPoll = rest.getForObject(
                "/api/v1/reservations/{id}", ReservationDetailResponse.class, hold.id());
        assertThat(afterPoll.reservation().paidAmountTry()).isEqualByComparingTo("8000.00");
        assertThat(afterPoll.reservation().remainingAmountTry()).isEqualByComparingTo("2000.00");
        assertThat(afterPoll.payments()).hasSize(2);
    }

    @Test
    void latePaymentOnExpiredHold_queuesAutomaticRefund() {
        PropertyResponse prop = createProperty("FLXL-" + shortId(), "8000.00", "0.30");
        LocalDate checkIn = LocalDate.now(ISTANBUL).plusDays(25);
        ReservationResponse hold = createHold(prop.id(), checkIn, checkIn.plusDays(2), null);

        // Timeout with debit -> UNKNOWN
        ResponseEntity<PaymentResponse> resp = pay(
                hold.id(), PaymentMethod.IBAN, "4000.00", "TIMEOUT_WITH_DEBIT", "late-" + hold.id());
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);

        // Force EXPIRED (simulating terminal expiry before late bank debit reconciled)
        jdbc.sql("UPDATE reservations SET status = 'EXPIRED' WHERE id = :id")
                .param("id", hold.id())
                .update();

        // Worker resolves late PAYMENT -> posts LATE_PAYMENT_RECEIPT and queues REFUND
        paymentWorker.pollUnknownIntents(50);

        ReservationDetailResponse detail = rest.getForObject(
                "/api/v1/reservations/{id}", ReservationDetailResponse.class, hold.id());
        assertThat(detail.reservation().status()).isEqualTo(ReservationStatus.EXPIRED);
        assertThat(detail.reservation().remainingAmountTry()).isEqualByComparingTo("0.00");
        assertThat(detail.payments()).anyMatch(p -> "PAYMENT".equals(p.kind()) && "SUCCEEDED".equals(p.status()));
        assertThat(detail.payments()).anyMatch(p -> "REFUND".equals(p.kind()) && "PENDING".equals(p.status()));

        paymentWorker.processPendingRefunds(50, MockBankMode.SUCCESS);
        TrialBalanceResponse tb = rest.getForObject("/api/v1/ledger/trial-balance", TrialBalanceResponse.class);
        assertThat(tb.balanced()).isTrue();
    }

    @Test
    void operatorHoldTtlIs180m_publicHoldTtlIs15m_publicPolicyIsDynamic_andUpdateTotalTransitionsAtPaid() {
        PropertyResponse prop = createProperty("FLXT-" + shortId(), "10000.00", "0.25");
        LocalDate checkIn = LocalDate.now(ISTANBUL).plusDays(18);
        Instant beforeOp = Instant.now();
        ReservationResponse opHold = createHold(prop.id(), checkIn, checkIn.plusDays(2), new BigDecimal("18000.00"));
        long opMinutes = Duration.between(beforeOp, opHold.holdExpiresAt()).toMinutes();
        assertThat(opMinutes).isBetween(178L, 181L);
        assertThat(opHold.totalAmountTry()).isEqualByComparingTo("18000.00");

        // Increase total -> 22,000
        ReservationResponse raised = patchTotal(opHold.id(), "22000.00", ReservationResponse.class).getBody();
        assertThat(raised.totalAmountTry()).isEqualByComparingTo("22000.00");

        // Pay 10,000 -> CONFIRMED
        pay(opHold.id(), PaymentMethod.IBAN, "10000.00", null, "tot-p1-" + opHold.id());

        // Reduce total below paid (9,000 < 10,000) -> 422
        ResponseEntity<String> below = patchTotal(opHold.id(), "9000.00", String.class);
        assertThat(below.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(below.getBody()).contains("TOTAL_BELOW_PAID_AMOUNT");

        // Reduce total to 12,000 -> stays CONFIRMED with remaining 2,000
        ReservationResponse reduced = patchTotal(opHold.id(), "12000.00", ReservationResponse.class).getBody();
        assertThat(reduced.status()).isEqualTo(ReservationStatus.CONFIRMED);
        assertThat(reduced.remainingAmountTry()).isEqualByComparingTo("2000.00");

        // Set total equal to paid (10,000) -> transitions to PAID_IN_FULL and recognizes revenue
        ReservationResponse settled = patchTotal(opHold.id(), "10000.00", ReservationResponse.class).getBody();
        assertThat(settled.status()).isEqualTo(ReservationStatus.PAID_IN_FULL);
        assertThat(settled.remainingAmountTry()).isEqualByComparingTo("0.00");

        Integer revCount = jdbc.sql("""
                SELECT COUNT(*) FROM ledger_entries
                 WHERE reference_type = 'REVENUE_RECOGNITION' AND reference_id = :id
                """)
                .param("id", opHold.id())
                .query(Integer.class)
                .single();
        assertThat(revCount).isEqualTo(1);

        // Public hold TTL is 15 minutes and dynamic cancellation policy shows property's 25% ratio
        HttpHeaders anon = new HttpHeaders();
        anon.set("X-Test-Anonymous", "true");
        PublicPropertyView pubProp = rest.exchange(
                "/api/v1/public/properties/{slug}",
                HttpMethod.GET,
                new HttpEntity<>(null, anon),
                PublicPropertyView.class,
                prop.slug()).getBody();
        assertThat(pubProp.cancellationPolicy()).contains("%25").contains("min(ilk odeme, toplam x %25)");

        HttpHeaders pubH = new HttpHeaders();
        pubH.set("X-Test-Anonymous", "true");
        pubH.set("Idempotency-Key", "pub-ttl-" + UUID.randomUUID());
        Instant beforePub = Instant.now();
        PublicReservationView pubHold = rest.postForEntity(
                "/api/v1/public/properties/{slug}/holds",
                new HttpEntity<>(new PublicCreateHoldRequest(
                        "Public Guest", "+90532" + String.format("%07d", (int) (Math.abs(System.nanoTime()) % 9_000_000L)),
                        checkIn.plusDays(5), checkIn.plusDays(7), null), pubH),
                PublicReservationView.class,
                prop.slug()).getBody();
        long pubMinutes = Duration.between(beforePub, pubHold.holdExpiresAt()).toMinutes();
        assertThat(pubMinutes).isBetween(13L, 16L);
        assertThat(pubHold.totalAmountTry()).isEqualByComparingTo("20000.00");
        assertThat(pubHold.cancellationPolicy()).contains("%25");
    }

    @Test
    void cancelPreviewAndOverrides_handleSevenDayBoundary_cappedFee_zeroAndFullOverride_lifoMix_andPaidGuard() {
        LocalDate today = LocalDate.now(ISTANBUL);

        // Case A: Exactly 7 days before check-in -> retained = 0
        PropertyResponse propA = createProperty("C7-" + shortId(), "10000.00", "0.30");
        ReservationResponse r7 = createHold(propA.id(), today.plusDays(7), today.plusDays(9), null);
        pay(r7.id(), PaymentMethod.IBAN, "20000.00", null, "c7-" + r7.id());
        CancelPreviewResponse prev7 = rest.getForObject(
                "/api/v1/reservations/{id}/cancel-preview", CancelPreviewResponse.class, r7.id());
        assertThat(prev7.daysBeforeCheckIn()).isEqualTo(7L);
        assertThat(prev7.suggestedRetainedTry()).isEqualByComparingTo("0.00");
        assertThat(prev7.suggestedRefundTry()).isEqualByComparingTo("20000.00");

        // Case B: 6 days before check-in, single 20,000 payment with 0.30 ratio -> min(20k, 6k) * 0.50 = 3,000 retained
        PropertyResponse propB = createProperty("C6-" + shortId(), "10000.00", "0.30");
        ReservationResponse r6 = createHold(propB.id(), today.plusDays(6), today.plusDays(8), null);
        pay(r6.id(), PaymentMethod.IBAN, "20000.00", null, "c6-" + r6.id());
        CancelPreviewResponse prev6 = rest.getForObject(
                "/api/v1/reservations/{id}/cancel-preview", CancelPreviewResponse.class, r6.id());
        assertThat(prev6.daysBeforeCheckIn()).isEqualTo(6L);
        assertThat(prev6.suggestedRetainedTry()).isEqualByComparingTo("3000.00");
        assertThat(prev6.suggestedRefundTry()).isEqualByComparingTo("17000.00");

        // Guard: mismatched expectedPaidTry returns 409 PAID_AMOUNT_CHANGED
        HttpHeaders badGuardH = new HttpHeaders();
        badGuardH.set("Idempotency-Key", "bad-exp-" + r6.id());
        ResponseEntity<String> mismatch = rest.postForEntity(
                "/api/v1/reservations/{id}/cancel",
                new HttpEntity<>(new CancelReservationRequest(new BigDecimal("17000.00"), new BigDecimal("15000.00")), badGuardH),
                String.class,
                r6.id());
        assertThat(mismatch.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(mismatch.getBody()).contains("PAID_AMOUNT_CHANGED");

        // Override refund to 0.00 (retain all 20,000)
        HttpHeaders zeroH = new HttpHeaders();
        zeroH.set("Idempotency-Key", "zero-ref-" + r6.id());
        CancelReservationResponse zeroRes = rest.postForEntity(
                "/api/v1/reservations/{id}/cancel",
                new HttpEntity<>(new CancelReservationRequest(BigDecimal.ZERO, new BigDecimal("20000.00")), zeroH),
                CancelReservationResponse.class,
                r6.id()).getBody();
        assertThat(zeroRes.refundAmountTry()).isEqualByComparingTo("0.00");
        assertThat(zeroRes.retainedFeeTry()).isEqualByComparingTo("20000.00");
        assertThat(zeroRes.refundStatus()).isEqualTo("NONE");

        // Case C: Full override on < 7 days + LIFO mixed methods (CASH 3k, IBAN 4k, CASH 5k; refund 7k -> CASH 5k, IBAN 2k)
        PropertyResponse propC = createProperty("CLIFO-" + shortId(), "10000.00", "0.30");
        ReservationResponse rMix = createHold(propC.id(), today.plusDays(4), today.plusDays(6), null);
        pay(rMix.id(), PaymentMethod.CASH, "3000.00", null, "m1-" + rMix.id());
        pay(rMix.id(), PaymentMethod.IBAN, "4000.00", null, "m2-" + rMix.id());
        pay(rMix.id(), PaymentMethod.CASH, "5000.00", null, "m3-" + rMix.id());

        HttpHeaders mixH = new HttpHeaders();
        mixH.set("Idempotency-Key", "lifo-cxl-" + rMix.id());
        CancelReservationResponse mixCxl = rest.postForEntity(
                "/api/v1/reservations/{id}/cancel",
                new HttpEntity<>(new CancelReservationRequest(new BigDecimal("7000.00"), new BigDecimal("12000.00")), mixH),
                CancelReservationResponse.class,
                rMix.id()).getBody();
        assertThat(mixCxl.refundAmountTry()).isEqualByComparingTo("7000.00");
        assertThat(mixCxl.retainedFeeTry()).isEqualByComparingTo("5000.00");

        List<Map<String, Object>> refunds = jdbc.sql("""
                SELECT method, amount_try FROM payment_intents
                 WHERE reservation_id = :id AND kind = 'REFUND'
                 ORDER BY method ASC
                """)
                .param("id", rMix.id())
                .query()
                .listOfRows();
        assertThat(refunds).hasSize(2);
        assertThat(refunds.get(0).get("method")).isEqualTo("CASH");
        assertThat(new BigDecimal(refunds.get(0).get("amount_try").toString())).isEqualByComparingTo("5000.00");
        assertThat(refunds.get(1).get("method")).isEqualTo("IBAN");
        assertThat(new BigDecimal(refunds.get(1).get("amount_try").toString())).isEqualByComparingTo("2000.00");

        paymentWorker.processPendingRefunds(50, MockBankMode.SUCCESS);
        TrialBalanceResponse tb = rest.getForObject("/api/v1/ledger/trial-balance", TrialBalanceResponse.class);
        assertThat(tb.balanced()).isTrue();

        // Case D: Full refund override on < 7 days
        PropertyResponse propD = createProperty("CFULL-" + shortId(), "10000.00", "0.30");
        ReservationResponse rFull = createHold(propD.id(), today.plusDays(3), today.plusDays(5), null);
        pay(rFull.id(), PaymentMethod.CASH, "4000.00", null, "cf-" + rFull.id());
        HttpHeaders cfH = new HttpHeaders();
        cfH.set("Idempotency-Key", "cf-cxl-" + rFull.id());
        CancelReservationResponse fullRef = rest.postForEntity(
                "/api/v1/reservations/{id}/cancel",
                new HttpEntity<>(new CancelReservationRequest(new BigDecimal("4000.00"), new BigDecimal("4000.00")), cfH),
                CancelReservationResponse.class,
                rFull.id()).getBody();
        assertThat(fullRef.refundAmountTry()).isEqualByComparingTo("4000.00");
        assertThat(fullRef.retainedFeeTry()).isEqualByComparingTo("0.00");
        assertThat(fullRef.refundStatus()).isEqualTo("SUCCEEDED");

        // Ensure stale sweeper does not expire HOLD with in-flight PAYMENT
        PropertyResponse propS = createProperty("CSWP-" + shortId(), "8000.00", "0.30");
        ReservationResponse holdInFlight = createHold(propS.id(), today.plusDays(30), today.plusDays(32), null);
        pay(holdInFlight.id(), PaymentMethod.POS, "3000.00", "TIMEOUT_WITH_DEBIT", "swp-" + holdInFlight.id());
        jdbc.sql("UPDATE reservations SET hold_expires_at = :past WHERE id = :id")
                .param("past", Timestamp.from(Instant.now().minusSeconds(120)))
                .param("id", holdInFlight.id())
                .update();
        holdExpirySweeper.sweepOnce(100);
        ReservationDetailResponse stillHold = rest.getForObject(
                "/api/v1/reservations/{id}", ReservationDetailResponse.class, holdInFlight.id());
        assertThat(stillHold.reservation().status()).isEqualTo(ReservationStatus.HOLD);
    }

    private PropertyResponse createProperty(String code, String nightlyRate, String depositRatio) {
        CreatePropertyRequest req = new CreatePropertyRequest(
                code, "Villa " + code, "Sapanca", 4,
                new BigDecimal(nightlyRate), new BigDecimal(depositRatio));
        ResponseEntity<PropertyResponse> resp = rest.postForEntity("/api/v1/properties", req, PropertyResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }

    private ReservationResponse createHold(UUID propId, LocalDate in, LocalDate out, BigDecimal totalOverride) {
        HttpHeaders h = new HttpHeaders();
        h.set("Idempotency-Key", "fp-hold-" + UUID.randomUUID());
        CreateHoldRequest req = new CreateHoldRequest(
                propId, "Esnek Odeme Misafir", "+905553331122", BookingChannel.WHATSAPP,
                in, out, null, null, totalOverride);
        ResponseEntity<ReservationResponse> resp = rest.postForEntity(
                "/api/v1/reservations/holds", new HttpEntity<>(req, h), ReservationResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }

    private ResponseEntity<PaymentResponse> pay(
            UUID resId, PaymentMethod method, String amount, String mockMode, String key) {
        HttpHeaders h = new HttpHeaders();
        h.set("Idempotency-Key", key);
        if (mockMode != null) {
            h.set("X-Mock-Bank-Mode", mockMode);
        }
        return rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(method, new BigDecimal(amount)), h),
                PaymentResponse.class,
                resId);
    }

    private ResponseEntity<String> payRaw(
            UUID resId, PaymentMethod method, String amount, String mockMode, String key) {
        HttpHeaders h = new HttpHeaders();
        h.set("Idempotency-Key", key);
        if (mockMode != null) {
            h.set("X-Mock-Bank-Mode", mockMode);
        }
        return rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(method, new BigDecimal(amount)), h),
                String.class,
                resId);
    }

    private <T> ResponseEntity<T> patchTotal(UUID resId, String total, Class<T> responseType) {
        return rest.exchange(
                "/api/v1/reservations/{id}/total",
                HttpMethod.PATCH,
                new HttpEntity<>(new UpdateReservationTotalRequest(new BigDecimal(total))),
                responseType,
                resId);
    }

    private Map<String, BigDecimal> netBalancesByCode() {
        TrialBalanceResponse tb = rest.getForObject("/api/v1/ledger/trial-balance", TrialBalanceResponse.class);
        assertThat(tb.balanced()).isTrue();
        return tb.accounts().stream()
                .collect(Collectors.toMap(AccountBalance::accountCode, AccountBalance::netBalanceTry));
    }

    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 6);
    }
}
