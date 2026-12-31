package com.villagov;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import com.villagov.auth.AuthDtos.CreateOrAssignOwnerRequest;
import com.villagov.auth.AuthDtos.LoginRequest;
import com.villagov.block.BlockDtos.BlockResponse;
import com.villagov.block.BlockDtos.CreateBlockRequest;
import com.villagov.ical.IcalDtos.CreateIcalFeedRequest;
import com.villagov.ical.IcalDtos.IcalFeedResponse;
import com.villagov.ical.IcalDtos.IcalSyncResultResponse;
import com.villagov.ledger.LedgerDtos.TrialBalanceResponse;
import com.villagov.payment.PaymentDtos.PayReservationRequest;
import com.villagov.payment.PaymentDtos.PaymentResponse;
import com.villagov.payment.PaymentDtos.ReversePaymentRequest;
import com.villagov.payment.PaymentKind;
import com.villagov.payment.PaymentMethod;
import com.villagov.property.PropertyDtos.CreatePropertyRequest;
import com.villagov.property.PropertyDtos.PropertyResponse;
import com.villagov.reconciliation.MismatchType;
import com.villagov.reconciliation.ReconciliationDtos.BankStatementItem;
import com.villagov.reconciliation.ReconciliationDtos.ReconciliationRunResponse;
import com.villagov.reconciliation.ReconciliationDtos.RunReconciliationRequest;
import com.villagov.reservation.BookingChannel;
import com.villagov.reservation.ReservationDtos.CreateHoldRequest;
import com.villagov.reservation.ReservationDtos.RescheduleReservationRequest;
import com.villagov.reservation.ReservationDtos.ReservationDetailResponse;
import com.villagov.reservation.ReservationDtos.ReservationResponse;
import com.villagov.reservation.ReservationStatus;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = {
    "villagov.payment.bank-gateway-enabled=false",
    "villagov.ical.allow-local-urls=true"
})
class ReviewFixesV9IntegrationTest extends AbstractIntegrationTest {

    private static final ZoneId ISTANBUL = ZoneId.of("Europe/Istanbul");
    private static final DateTimeFormatter ICS_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");

    @Test
    void reconciliation_matchesManualIbanWithAndWithoutBankRef_andExcludesReversedPayments() {
        PropertyResponse prop = createProperty("REC9-" + shortId(), new BigDecimal("5000.00"));
        LocalDate base = LocalDate.now(ISTANBUL).plusDays(50);

        // 1. Manual IBAN payment WITH explicit bankReference
        ReservationResponse r1 = createHold(prop.id(), base, base.plusDays(2), new BigDecimal("10000.00"));
        String explicitRef = "EFT-REF-" + shortId();
        PaymentResponse p1 = payManual(r1.id(), PaymentMethod.IBAN, new BigDecimal("1234.56"), explicitRef);
        assertThat(p1.providerTxId()).isEqualTo(explicitRef);

        // 2. Manual IBAN payment WITHOUT bankReference (fallback match by exact amount + direction)
        ReservationResponse r2 = createHold(prop.id(), base.plusDays(3), base.plusDays(5), new BigDecimal("10000.00"));
        PaymentResponse p2 = payManual(r2.id(), PaymentMethod.IBAN, new BigDecimal("2345.67"), null);
        assertThat(p2.providerTxId()).isNull();

        // 3. Manual IBAN payment that gets REVERSED (neither original nor reversal should appear in reconciliation)
        ReservationResponse r3 = createHold(prop.id(), base.plusDays(6), base.plusDays(8), new BigDecimal("10000.00"));
        PaymentResponse p3 = payManual(r3.id(), PaymentMethod.IBAN, new BigDecimal("3456.78"), "EFT-REV-" + shortId());
        reversePayment(r3.id(), p3.paymentIntentId(), "Yanlis giris");

        LocalDate today = LocalDate.now(ISTANBUL);
        RunReconciliationRequest req = new RunReconciliationRequest(
                today,
                List.of(
                        new BankStatementItem(explicitRef, new BigDecimal("1234.56"), "CREDIT"),
                        new BankStatementItem("BANK-NO-REF-" + shortId(), new BigDecimal("2345.67"), "CREDIT")));

        ResponseEntity<ReconciliationRunResponse> runResp =
                rest.postForEntity("/api/v1/reconciliation/runs", req, ReconciliationRunResponse.class);
        assertThat(runResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        ReconciliationRunResponse run = runResp.getBody();
        assertThat(run).isNotNull();

        // Verify none of our three test entries produced mismatches (exact ref matched, null ref fallback matched, reversed excluded)
        assertThat(run.mismatches())
                .noneMatch(m -> explicitRef.equals(m.providerTxId()))
                .noneMatch(m -> m.paymentIntentId() != null && m.paymentIntentId().equals(p2.paymentIntentId()))
                .noneMatch(m -> m.paymentIntentId() != null && m.paymentIntentId().equals(p3.paymentIntentId()))
                .noneMatch(m -> m.mismatchType() == MismatchType.MISSING_IN_LEDGER
                        && m.bankAmountTry() != null
                        && m.bankAmountTry().compareTo(new BigDecimal("2345.67")) == 0);
        assertThat(run.matchedCount()).isGreaterThanOrEqualTo(2);
    }

    @Test
    void icalSync_rejects200HtmlMaintenancePage_andPreservesExistingBlocks() throws Exception {
        PropertyResponse prop = createProperty("ICH9-" + shortId(), new BigDecimal("6000.00"));
        LocalDate start = LocalDate.now(ISTANBUL).plusDays(25);
        LocalDate end = start.plusDays(2);

        String validIcs = buildSingleEventIcs("valid-uid-1", start, end, "Reserved");
        String htmlPage = "<html><body><h1>Maintenance in progress</h1></body></html>";
        String[] bodyRef = {validIcs};
        String[] ctRef = {"text/calendar"};

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/cal.ics", exchange -> {
            byte[] bytes = bodyRef[0].getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", ctRef[0]);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/cal.ics";
            IcalFeedResponse feed = rest.postForEntity(
                    "/api/v1/properties/{id}/ical-feeds",
                    new CreateIcalFeedRequest("Airbnb", url),
                    IcalFeedResponse.class,
                    prop.id()).getBody();
            assertThat(feed).isNotNull();

            // Initial valid sync creates 1 ICAL block
            IcalSyncResultResponse ok = rest.postForEntity(
                    "/api/v1/properties/{id}/ical-feeds/{fid}/sync",
                    null,
                    IcalSyncResultResponse.class,
                    prop.id(),
                    feed.id()).getBody();
            assertThat(ok.importedCount()).isEqualTo(1);

            // Switch upstream response to HTTP 200 HTML maintenance page
            bodyRef[0] = htmlPage;
            ctRef[0] = "text/html";
            ResponseEntity<String> badResp = rest.postForEntity(
                    "/api/v1/properties/{id}/ical-feeds/{fid}/sync",
                    null,
                    String.class,
                    prop.id(),
                    feed.id());
            assertThat(badResp.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
            assertThat(badResp.getBody()).contains("ICAL_INVALID_PAYLOAD");

            // Existing imported block MUST still be preserved and blocking new holds
            BlockResponse[] blocks = rest.getForObject(
                    "/api/v1/blocks?propertyId={pid}", BlockResponse[].class, prop.id());
            assertThat(blocks).hasSize(1);
            assertThat(blocks[0].startDate()).isEqualTo(start);

            // Feed status MUST be ERROR (not OK)
            IcalFeedResponse[] feeds = rest.getForObject(
                    "/api/v1/properties/{id}/ical-feeds", IcalFeedResponse[].class, prop.id());
            assertThat(feeds).hasSize(1);
            assertThat(feeds[0].lastStatus()).isEqualTo("ERROR");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void icalSync_abortsOversizedPayloadOver2Mb_andPreservesExistingBlocks() throws Exception {
        PropertyResponse prop = createProperty("ICSZ-" + shortId(), new BigDecimal("6000.00"));
        LocalDate start = LocalDate.now(ISTANBUL).plusDays(40);
        LocalDate end = start.plusDays(2);

        String validIcs = buildSingleEventIcs("size-uid-1", start, end, "Reserved");
        String oversized = "BEGIN:VCALENDAR\r\n" + "X-PAD:" + "A".repeat(2 * 1024 * 1024 + 4096) + "\r\nEND:VCALENDAR\r\n";
        String[] bodyRef = {validIcs};

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/big.ics", exchange -> {
            byte[] bytes = bodyRef[0].getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/calendar");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/big.ics";
            IcalFeedResponse feed = rest.postForEntity(
                    "/api/v1/properties/{id}/ical-feeds",
                    new CreateIcalFeedRequest("Booking", url),
                    IcalFeedResponse.class,
                    prop.id()).getBody();

            rest.postForEntity(
                    "/api/v1/properties/{id}/ical-feeds/{fid}/sync",
                    null,
                    IcalSyncResultResponse.class,
                    prop.id(),
                    feed.id());

            bodyRef[0] = oversized;
            ResponseEntity<String> bigResp = rest.postForEntity(
                    "/api/v1/properties/{id}/ical-feeds/{fid}/sync",
                    null,
                    String.class,
                    prop.id(),
                    feed.id());
            assertThat(bigResp.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
            assertThat(bigResp.getBody()).contains("ICAL_SYNC_FAILED");

            BlockResponse[] blocks = rest.getForObject(
                    "/api/v1/blocks?propertyId={pid}", BlockResponse[].class, prop.id());
            assertThat(blocks).hasSize(1);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void icalSync_persistsSkippedConflicts_andEnqueuesConflictOutboxEvent() throws Exception {
        PropertyResponse prop = createProperty("ICCF-" + shortId(), new BigDecimal("6000.00"));
        LocalDate conflictStart = LocalDate.now(ISTANBUL).plusDays(35);
        LocalDate conflictEnd = conflictStart.plusDays(2);
        createHold(prop.id(), conflictStart, conflictEnd, null);

        String ics = buildSingleEventIcs("conflict-uid-1", conflictStart, conflictEnd, "Overbooking");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/conflict.ics", exchange -> {
            byte[] bytes = ics.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/calendar");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/conflict.ics";
            IcalFeedResponse feed = rest.postForEntity(
                    "/api/v1/properties/{id}/ical-feeds",
                    new CreateIcalFeedRequest("Airbnb", url),
                    IcalFeedResponse.class,
                    prop.id()).getBody();

            IcalSyncResultResponse synced = rest.postForEntity(
                    "/api/v1/properties/{id}/ical-feeds/{fid}/sync",
                    null,
                    IcalSyncResultResponse.class,
                    prop.id(),
                    feed.id()).getBody();
            assertThat(synced.importedCount()).isZero();
            assertThat(synced.skippedConflicts()).isEqualTo(1);
            assertThat(synced.feed().skippedConflicts()).isEqualTo(1);

            Integer outboxCount = jdbc.sql("""
                    SELECT COUNT(*) FROM outbox_events
                     WHERE tenant_id = :tid
                       AND aggregate_id = :pid
                       AND event_type = 'ICAL_SYNC_CONFLICT_DETECTED'
                    """)
                    .param("tid", DEFAULT_TEST_TENANT_ID)
                    .param("pid", prop.id())
                    .query(Integer.class)
                    .single();
            assertThat(outboxCount).isEqualTo(1);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void ownerPortal_subtractsReversedPaymentFromMonthlyCollection() {
        PropertyResponse prop = createProperty("OWN9-" + shortId(), new BigDecimal("4000.00"));
        LocalDate start = LocalDate.now(ISTANBUL).plusDays(5);
        ReservationResponse hold = createHold(prop.id(), start, start.plusDays(2), new BigDecimal("8000.00"));

        PaymentResponse p1 = payManual(hold.id(), PaymentMethod.IBAN, new BigDecimal("4000.00"), null);
        reversePayment(hold.id(), p1.paymentIntentId(), "Hatali 4000");

        String ownerEmail = "owner9-" + shortId().toLowerCase() + "@test.local";
        ResponseEntity<String> ownerCreate = rest.postForEntity(
                "/api/v1/owners",
                new CreateOrAssignOwnerRequest("Ev Sahibi Test", ownerEmail, "OwnerPass123!", List.of(prop.id())),
                String.class);
        assertThat(ownerCreate.getStatusCode()).isIn(HttpStatus.OK, HttpStatus.CREATED);

        HttpHeaders anon = new HttpHeaders();
        anon.set("X-Test-Anonymous", "true");
        ResponseEntity<Map> loginResp = rest.postForEntity(
                "/api/v1/auth/login",
                new HttpEntity<>(new LoginRequest(ownerEmail, "OwnerPass123!"), anon),
                Map.class);
        assertThat(loginResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        String ownerToken = (String) loginResp.getBody().get("accessToken");

        HttpHeaders ownerHeaders = new HttpHeaders();
        ownerHeaders.setBearerAuth(ownerToken);
        ownerHeaders.set("X-Test-Anonymous", "true");
        String month = YearMonth.from(LocalDate.now(ISTANBUL)).toString();
        ResponseEntity<Map> overview = rest.exchange(
                "/api/v1/owner/overview?month={m}&propertyId={pid}",
                HttpMethod.GET,
                new HttpEntity<>(null, ownerHeaders),
                Map.class,
                month,
                prop.id());
        assertThat(overview.getStatusCode()).isEqualTo(HttpStatus.OK);
        BigDecimal collected = new BigDecimal(String.valueOf(overview.getBody().get("collectedInMonthTry")));
        assertThat(collected).isEqualByComparingTo("0.00");
    }

    @Test
    void reschedule_paidInFullReservationWithHigherTotal_reopensToConfirmedReversesRevenueAndRebalancesOnRepayment() {
        PropertyResponse prop = createProperty("RSCH9-" + shortId(), new BigDecimal("5000.00"));
        LocalDate start = LocalDate.now(ISTANBUL).plusDays(15);

        // 1. Create 2-night reservation (10,000) and pay in full -> PAID_IN_FULL
        ReservationResponse hold = createHold(prop.id(), start, start.plusDays(2), new BigDecimal("10000.00"));
        PaymentResponse firstPay = payManual(hold.id(), PaymentMethod.IBAN, new BigDecimal("10000.00"), null);
        assertThat(firstPay.reservationStatus()).isEqualTo(ReservationStatus.PAID_IN_FULL.name());

        // 2. Reject lowering total below paid (10,000 -> 8,000)
        HttpHeaders badH = new HttpHeaders();
        badH.set("Idempotency-Key", "rsch9-low-" + UUID.randomUUID());
        ResponseEntity<String> lowResp = rest.postForEntity(
                "/api/v1/reservations/{id}/reschedule",
                new HttpEntity<>(new RescheduleReservationRequest(start, start.plusDays(1), new BigDecimal("8000.00")), badH),
                String.class,
                hold.id());
        assertThat(lowResp.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(lowResp.getBody()).contains("TOTAL_BELOW_PAID_AMOUNT");

        // 3. Extend to 4 nights with higher total (20,000) -> reopens to CONFIRMED, remaining = 10,000
        HttpHeaders extH = new HttpHeaders();
        extH.set("Idempotency-Key", "rsch9-ext-" + UUID.randomUUID());
        ReservationResponse extended = rest.postForEntity(
                "/api/v1/reservations/{id}/reschedule",
                new HttpEntity<>(new RescheduleReservationRequest(start, start.plusDays(4), new BigDecimal("20000.00")), extH),
                ReservationResponse.class,
                hold.id()).getBody();
        assertThat(extended.status()).isEqualTo(ReservationStatus.CONFIRMED);
        assertThat(extended.totalAmountTry()).isEqualByComparingTo("20000.00");
        assertThat(extended.paidAmountTry()).isEqualByComparingTo("10000.00");
        assertThat(extended.remainingAmountTry()).isEqualByComparingTo("10000.00");

        // 4. Pay remaining 10,000 -> PAID_IN_FULL again & revenue re-recognized once for 20,000
        PaymentResponse secondPay = payManual(hold.id(), PaymentMethod.CASH, new BigDecimal("10000.00"), null);
        assertThat(secondPay.reservationStatus()).isEqualTo(ReservationStatus.PAID_IN_FULL.name());

        ReservationDetailResponse detail =
                rest.getForObject("/api/v1/reservations/{id}", ReservationDetailResponse.class, hold.id());
        assertThat(detail.reservation().status()).isEqualTo(ReservationStatus.PAID_IN_FULL);
        assertThat(detail.reservation().remainingAmountTry()).isEqualByComparingTo("0.00");

        // Verify trial balance is balanced AND net BOOKING_REVENUE impact for this reservation is exactly 20,000.00
        TrialBalanceResponse tb = rest.getForObject("/api/v1/ledger/trial-balance", TrialBalanceResponse.class);
        assertThat(tb.balanced()).isTrue();

        BigDecimal resRevenueNet = jdbc.sql("""
                SELECT COALESCE(SUM(l.credit_try - l.debit_try), 0.00)
                  FROM ledger_entries e
                  JOIN ledger_lines l ON l.entry_id = e.id
                  JOIN ledger_accounts a ON a.id = l.account_id
                 WHERE e.tenant_id = :tid
                   AND e.reservation_id = :resId
                   AND a.code = 'BOOKING_REVENUE'
                """)
                .param("tid", DEFAULT_TEST_TENANT_ID)
                .param("resId", hold.id())
                .query(BigDecimal.class)
                .single();
        assertThat(resRevenueNet).isEqualByComparingTo("20000.00");
    }

    private PropertyResponse createProperty(String code, BigDecimal rate) {
        CreatePropertyRequest req = new CreatePropertyRequest(
                code, "Villa " + code, "Sapanca", 4, rate, new BigDecimal("0.30"));
        ResponseEntity<PropertyResponse> resp = rest.postForEntity("/api/v1/properties", req, PropertyResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }

    private ReservationResponse createHold(UUID propId, LocalDate in, LocalDate out, BigDecimal total) {
        HttpHeaders h = new HttpHeaders();
        h.set("Idempotency-Key", "v9-hold-" + UUID.randomUUID());
        CreateHoldRequest req = new CreateHoldRequest(
                propId, "Test Misafir", "+905551112233", BookingChannel.WHATSAPP, in, out, null, null, total);
        ResponseEntity<ReservationResponse> resp = rest.postForEntity(
                "/api/v1/reservations/holds", new HttpEntity<>(req, h), ReservationResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }

    private PaymentResponse payManual(UUID resId, PaymentMethod method, BigDecimal amount, String bankRef) {
        HttpHeaders h = new HttpHeaders();
        h.set("Idempotency-Key", "v9-pay-" + UUID.randomUUID());
        PayReservationRequest req = new PayReservationRequest(PaymentKind.PAYMENT, method, amount, bankRef);
        ResponseEntity<PaymentResponse> resp = rest.postForEntity(
                "/api/v1/reservations/{id}/payments", new HttpEntity<>(req, h), PaymentResponse.class, resId);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return resp.getBody();
    }

    private PaymentResponse reversePayment(UUID resId, UUID paymentId, String reason) {
        HttpHeaders h = new HttpHeaders();
        h.set("Idempotency-Key", "v9-rev-" + UUID.randomUUID());
        ResponseEntity<PaymentResponse> resp = rest.postForEntity(
                "/api/v1/reservations/{id}/payments/{pid}/reverse",
                new HttpEntity<>(new ReversePaymentRequest(reason), h),
                PaymentResponse.class,
                resId,
                paymentId);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return resp.getBody();
    }

    private static String buildSingleEventIcs(String uid, LocalDate start, LocalDate end, String summary) {
        return "BEGIN:VCALENDAR\r\n"
                + "VERSION:2.0\r\n"
                + "BEGIN:VEVENT\r\n"
                + "UID:" + uid + "\r\n"
                + "DTSTART;VALUE=DATE:" + ICS_DATE.format(start) + "\r\n"
                + "DTEND;VALUE=DATE:" + ICS_DATE.format(end) + "\r\n"
                + "SUMMARY:" + summary + "\r\n"
                + "END:VEVENT\r\n"
                + "END:VCALENDAR\r\n";
    }

    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    }
}
