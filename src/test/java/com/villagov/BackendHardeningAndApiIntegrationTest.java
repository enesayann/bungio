package com.villagov;

import static org.assertj.core.api.Assertions.assertThat;

import com.villagov.ledger.LedgerDtos.AccountBalance;
import com.villagov.ledger.LedgerDtos.JournalEntryResponse;
import com.villagov.ledger.LedgerDtos.TrialBalanceResponse;
import com.villagov.payment.MockBankMode;
import com.villagov.payment.PaymentAndRefundWorker;
import com.villagov.payment.PaymentDtos.CancelReservationResponse;
import com.villagov.payment.PaymentDtos.PayReservationRequest;
import com.villagov.payment.PaymentDtos.PaymentResponse;
import com.villagov.payment.PaymentKind;
import com.villagov.payment.PaymentMethod;
import com.villagov.property.PropertyDtos.CreatePropertyRequest;
import com.villagov.property.PropertyDtos.PropertyResponse;
import com.villagov.property.PropertyDtos.UpdatePropertyRequest;
import com.villagov.reconciliation.ReconciliationDtos.ReconciliationRunSummary;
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
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

class BackendHardeningAndApiIntegrationTest extends AbstractIntegrationTest {

    private static final ZoneId ISTANBUL = ZoneId.of("Europe/Istanbul");

    @Autowired
    private PaymentAndRefundWorker paymentWorker;

    @Autowired
    private HoldExpirySweeper holdExpirySweeper;

    @Test
    void mixedCashAndBankCancellation_splitsRefundByOriginalChannel_andKeepsAccountsExact() {
        Map<String, BigDecimal> before = netBalancesByCode();

        PropertyResponse prop = createProperty("MIX-" + UUID.randomUUID().toString().substring(0, 8));
        LocalDate checkIn = LocalDate.now(ISTANBUL).plusDays(3); // < 7 days -> 50% deposit retained (3,000 TL)
        ReservationResponse hold = createHold(prop.id(), "Karma Odeme Misafir", checkIn, checkIn.plusDays(2));
        // Total = 20,000 TL; Deposit = 6,000 TL (CASH); Remainder = 14,000 TL (IBAN)
        pay(hold.id(), PaymentMethod.CASH, new BigDecimal("6000.00"), null);
        pay(hold.id(), PaymentMethod.IBAN, new BigDecimal("14000.00"), null);

        HttpHeaders ch = new HttpHeaders();
        ch.set("Idempotency-Key", "mix-cxl-" + hold.id());
        ResponseEntity<CancelReservationResponse> cxl = rest.postForEntity(
                "/api/v1/reservations/{id}/cancel",
                new HttpEntity<>(null, ch),
                CancelReservationResponse.class,
                hold.id());
        assertThat(cxl.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(cxl.getBody().retainedFeeTry()).isEqualByComparingTo("3000.00");
        assertThat(cxl.getBody().refundAmountTry()).isEqualByComparingTo("17000.00");
        assertThat(cxl.getBody().refundStatus()).isEqualTo("PENDING");

        // Settle the pending IBAN refund leg (14,000 TL)
        paymentWorker.processPendingRefunds(50, MockBankMode.SUCCESS);

        ReservationDetailResponse detail = rest.getForObject(
                "/api/v1/reservations/{id}", ReservationDetailResponse.class, hold.id());
        assertThat(detail.payments()).hasSize(4); // DEPOSIT(CASH), REMAINDER(IBAN), REFUND(CASH 3k), REFUND(IBAN 14k)

        Map<String, BigDecimal> after = netBalancesByCode();
        assertThat(after.get("CASH_ON_HAND").subtract(before.get("CASH_ON_HAND")))
                .isEqualByComparingTo("3000.00");
        assertThat(after.get("BANK_CLEARING").subtract(before.get("BANK_CLEARING")))
                .isEqualByComparingTo("0.00");
        assertThat(after.get("BOOKING_REVENUE").subtract(before.get("BOOKING_REVENUE")))
                .isEqualByComparingTo("3000.00");
        assertThat(after.get("DEPOSIT_LIABILITY").subtract(before.get("DEPOSIT_LIABILITY")))
                .isEqualByComparingTo("0.00");
    }

    @Test
    void cancelWhileRemainderUnknown_isBlockedWith409_untilWorkerPollsAndResolves() {
        PropertyResponse prop = createProperty("INF-" + UUID.randomUUID().toString().substring(0, 8));
        LocalDate checkIn = LocalDate.now(ISTANBUL).plusDays(14);
        ReservationResponse hold = createHold(prop.id(), "Timeout Misafir", checkIn, checkIn.plusDays(2));

        pay(hold.id(), PaymentMethod.IBAN, new BigDecimal("6000.00"), null);
        ResponseEntity<PaymentResponse> remResp = pay(
                hold.id(), PaymentMethod.POS, new BigDecimal("14000.00"), "TIMEOUT_WITH_DEBIT");
        assertThat(remResp.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);

        // Attempting to cancel while REMAINDER is UNKNOWN at bank must fail with 409 PAYMENT_IN_FLIGHT
        HttpHeaders ch1 = new HttpHeaders();
        ch1.set("Idempotency-Key", "inf-cxl-1-" + hold.id());
        ResponseEntity<String> blocked = rest.postForEntity(
                "/api/v1/reservations/{id}/cancel", new HttpEntity<>(null, ch1), String.class, hold.id());
        assertThat(blocked.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(blocked.getBody()).contains("PAYMENT_IN_FLIGHT");

        // Worker resolves UNKNOWN -> PAID_IN_FULL; subsequent cancel succeeds cleanly
        paymentWorker.pollUnknownIntents(50);

        HttpHeaders ch2 = new HttpHeaders();
        ch2.set("Idempotency-Key", "inf-cxl-2-" + hold.id());
        ResponseEntity<CancelReservationResponse> okCxl = rest.postForEntity(
                "/api/v1/reservations/{id}/cancel",
                new HttpEntity<>(null, ch2),
                CancelReservationResponse.class,
                hold.id());
        assertThat(okCxl.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(okCxl.getBody().refundAmountTry()).isEqualByComparingTo("20000.00");
        paymentWorker.processPendingRefunds(50, MockBankMode.SUCCESS);
    }

    @Test
    void concurrentRefundWorkers_claimViaSkipLockedLease_andProcessEachRefundExactlyOnce() throws Exception {
        // Ensure no leftover pending refunds from prior tests
        paymentWorker.processPendingRefunds(100, MockBankMode.SUCCESS);

        PropertyResponse prop = createProperty("WRK-" + UUID.randomUUID().toString().substring(0, 8));
        LocalDate checkIn = LocalDate.now(ISTANBUL).plusDays(15);
        ReservationResponse hold = createHold(prop.id(), "Worker Lease Misafir", checkIn, checkIn.plusDays(2));
        pay(hold.id(), PaymentMethod.IBAN, new BigDecimal("6000.00"), null);

        HttpHeaders ch = new HttpHeaders();
        ch.set("Idempotency-Key", "wrk-cxl-" + hold.id());
        CancelReservationResponse cxl = rest.postForEntity(
                "/api/v1/reservations/{id}/cancel",
                new HttpEntity<>(null, ch),
                CancelReservationResponse.class,
                hold.id()).getBody();

        int threads = 10;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                return paymentWorker.processPendingRefunds(50, MockBankMode.SUCCESS);
            }));
        }
        ready.await();
        start.countDown();

        int totalClaimed = 0;
        for (Future<Integer> f : futures) {
            totalClaimed += f.get();
        }
        pool.shutdown();

        assertThat(totalClaimed).isEqualTo(1);
        Integer ledgerEntries = jdbc.sql("""
                SELECT COUNT(*) FROM ledger_entries
                 WHERE reference_type = 'REFUND_SETTLEMENT' AND reference_id = :refId
                """)
                .param("refId", cxl.refundIntentId())
                .query(Integer.class)
                .single();
        assertThat(ledgerEntries).isEqualTo(1);
    }

    @Test
    void validationHardening_returns4xxOnPastCheckIn_invalidMockHeader_andMalformedCsv() {
        PropertyResponse prop = createProperty("VAL-" + UUID.randomUUID().toString().substring(0, 8));
        LocalDate yesterday = LocalDate.now(ISTANBUL).minusDays(1);

        HttpHeaders hh = new HttpHeaders();
        hh.set("Idempotency-Key", "past-" + UUID.randomUUID());
        ResponseEntity<String> pastResp = rest.postForEntity(
                "/api/v1/reservations/holds",
                new HttpEntity<>(new CreateHoldRequest(
                        prop.id(), "Gecmis Misafir", "+905551112233", BookingChannel.WEB,
                        yesterday, yesterday.plusDays(2), null), hh),
                String.class);
        assertThat(pastResp.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(pastResp.getBody()).contains("CHECKIN_DATE_IN_PAST");

        ReservationResponse validHold = createHold(
                prop.id(), "Gecerli Misafir", LocalDate.now(ISTANBUL).plusDays(5), LocalDate.now(ISTANBUL).plusDays(7));
        HttpHeaders badMock = new HttpHeaders();
        badMock.set("Idempotency-Key", "bad-mock-" + UUID.randomUUID());
        badMock.set("X-Mock-Bank-Mode", "NOT_A_REAL_MODE");
        ResponseEntity<String> mockResp = rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(PaymentKind.PAYMENT, PaymentMethod.IBAN, new BigDecimal("6000.00")), badMock),
                String.class,
                validHold.id());
        assertThat(mockResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(mockResp.getBody()).contains("INVALID_MOCK_BANK_MODE");

        HttpHeaders csvHeaders = new HttpHeaders();
        csvHeaders.setContentType(MediaType.valueOf("text/csv"));
        ResponseEntity<String> badAmtCsv = rest.postForEntity(
                "/api/v1/reconciliation/runs?businessDate=2028-01-10",
                new HttpEntity<>("provider_tx_id,amount_try,tx_type\nTX-1,not_a_number,CREDIT", csvHeaders),
                String.class);
        assertThat(badAmtCsv.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(badAmtCsv.getBody()).contains("INVALID_CSV_ROW");

        ResponseEntity<String> badTypeCsv = rest.postForEntity(
                "/api/v1/reconciliation/runs?businessDate=2028-01-10",
                new HttpEntity<>("provider_tx_id,amount_try,tx_type\nTX-1,100.00,WIRE", csvHeaders),
                String.class);
        assertThat(badTypeCsv.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(badTypeCsv.getBody()).contains("INVALID_STATEMENT_ROW");
    }

    @Test
    void uiReadPatchReleaseHoldCorsAndExpiredIdempotencyPurge_workEndToEnd() {
        PropertyResponse prop = createProperty("UIR-" + UUID.randomUUID().toString().substring(0, 8));

        // PATCH property nightly rate
        PropertyResponse patched = rest.exchange(
                "/api/v1/properties/{id}",
                HttpMethod.PATCH,
                new HttpEntity<>(new UpdatePropertyRequest("Sapanca Golu Deluxe", null, 8, new BigDecimal("12500.00"), null, null)),
                PropertyResponse.class,
                prop.id()).getBody();
        assertThat(patched.name()).isEqualTo("Sapanca Golu Deluxe");
        assertThat(patched.nightlyRateTry()).isEqualByComparingTo("12500.00");

        // GET /api/v1/properties list & single get
        List<PropertyResponse> props = rest.exchange(
                "/api/v1/properties?activeOnly=true",
                HttpMethod.GET,
                null,
                new ParameterizedTypeReference<List<PropertyResponse>>() {}).getBody();
        assertThat(props).anyMatch(p -> p.id().equals(prop.id()));

        // Create hold -> search via GET /api/v1/reservations -> manual release-hold -> rebook same dates!
        LocalDate checkIn = LocalDate.now(ISTANBUL).plusDays(25);
        ReservationResponse hold = createHold(prop.id(), "Aranan Misafir", checkIn, checkIn.plusDays(2));

        List<ReservationResponse> found = rest.exchange(
                "/api/v1/reservations?propertyId={pid}&status=HOLD&q=aranan",
                HttpMethod.GET,
                null,
                new ParameterizedTypeReference<List<ReservationResponse>>() {},
                prop.id()).getBody();
        assertThat(found).extracting(ReservationResponse::id).contains(hold.id());

        ReservationResponse released = rest.postForObject(
                "/api/v1/reservations/{id}/release-hold", null, ReservationResponse.class, hold.id());
        assertThat(released.status()).isEqualTo(ReservationStatus.EXPIRED);

        // Same dates can immediately be booked after manual release!
        ReservationResponse rebooked = createHold(prop.id(), "Yeni Misafir", checkIn, checkIn.plusDays(2));
        pay(rebooked.id(), PaymentMethod.CASH, new BigDecimal("6000.00"), null);

        // GET /api/v1/ledger/entries & GET /api/v1/reconciliation/runs
        List<JournalEntryResponse> entries = rest.exchange(
                "/api/v1/ledger/entries?limit=5",
                HttpMethod.GET,
                null,
                new ParameterizedTypeReference<List<JournalEntryResponse>>() {}).getBody();
        assertThat(entries).isNotEmpty();
        assertThat(entries.get(0).lines()).hasSizeGreaterThanOrEqualTo(2);

        List<ReconciliationRunSummary> runs = rest.exchange(
                "/api/v1/reconciliation/runs?limit=5",
                HttpMethod.GET,
                null,
                new ParameterizedTypeReference<List<ReconciliationRunSummary>>() {}).getBody();
        assertThat(runs).isNotNull();

        // CORS preflight check from http://localhost:3000
        HttpHeaders corsHeaders = new HttpHeaders();
        corsHeaders.setOrigin("http://localhost:3000");
        corsHeaders.setAccessControlRequestMethod(HttpMethod.POST);
        corsHeaders.setAccessControlRequestHeaders(List.of("Content-Type", "Idempotency-Key"));
        ResponseEntity<Void> preflight = rest.exchange(
                "/api/v1/reservations/holds", HttpMethod.OPTIONS, new HttpEntity<>(null, corsHeaders), Void.class);
        assertThat(preflight.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(preflight.getHeaders().getAccessControlAllowOrigin()).isEqualTo("http://localhost:3000");

        // Expired idempotency_keys row cleanup check
        UUID expiredKeyRowId = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO idempotency_keys (
                    id, tenant_id, scope, idempotency_key, request_hash, status, http_status, created_at, updated_at, expires_at
                ) VALUES (
                    :id, :tid, 'TEST_SCOPE', :key, :hash, 'COMPLETED', 200, :past, :past, :past
                )
                """)
                .param("id", expiredKeyRowId)
                .param("tid", DEFAULT_TEST_TENANT_ID)
                .param("key", "expired-" + expiredKeyRowId)
                .param("hash", "0".repeat(64))
                .param("past", Timestamp.from(Instant.now().minusSeconds(3600)))
                .update();

        holdExpirySweeper.sweepOnce(100);
        Integer remaining = jdbc.sql("SELECT COUNT(*) FROM idempotency_keys WHERE id = :id")
                .param("id", expiredKeyRowId)
                .query(Integer.class)
                .single();
        assertThat(remaining).isZero();
    }

    private Map<String, BigDecimal> netBalancesByCode() {
        TrialBalanceResponse tb = rest.getForObject("/api/v1/ledger/trial-balance", TrialBalanceResponse.class);
        assertThat(tb.balanced()).isTrue();
        return tb.accounts().stream()
                .collect(Collectors.toMap(AccountBalance::accountCode, AccountBalance::netBalanceTry));
    }

    private PropertyResponse createProperty(String code) {
        CreatePropertyRequest req = new CreatePropertyRequest(
                code, "Villa " + code, "Sapanca", 6, new BigDecimal("10000.00"), new BigDecimal("0.30"));
        ResponseEntity<PropertyResponse> resp = rest.postForEntity("/api/v1/properties", req, PropertyResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }

    private ReservationResponse createHold(UUID propId, String guestName, LocalDate in, LocalDate out) {
        HttpHeaders h = new HttpHeaders();
        h.set("Idempotency-Key", "hold-" + UUID.randomUUID());
        CreateHoldRequest req = new CreateHoldRequest(
                propId, guestName, "+905554443322", BookingChannel.WHATSAPP, in, out, null);
        ResponseEntity<ReservationResponse> resp = rest.postForEntity(
                "/api/v1/reservations/holds", new HttpEntity<>(req, h), ReservationResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }

    private ResponseEntity<PaymentResponse> pay(
            UUID resId, PaymentMethod method, BigDecimal amountTry, String mockMode) {
        HttpHeaders h = new HttpHeaders();
        h.set("Idempotency-Key", "pay-" + UUID.randomUUID());
        if (mockMode != null) {
            h.set("X-Mock-Bank-Mode", mockMode);
        }
        return rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(PaymentKind.PAYMENT, method, amountTry), h),
                PaymentResponse.class,
                resId);
    }
}
