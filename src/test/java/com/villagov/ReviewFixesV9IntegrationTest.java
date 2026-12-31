package com.villagov;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import com.villagov.auth.AuthDtos.AuthResponse;
import com.villagov.auth.AuthDtos.CreateOrAssignOwnerRequest;
import com.villagov.auth.AuthDtos.LoginRequest;
import com.villagov.auth.AuthDtos.RegisterOperatorRequest;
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
        assertThat(run.matchedCount()).isGreaterThanOrEqualTo(1);
        assertThat(run.fallbackMatchedCount()).isGreaterThanOrEqualTo(1);
        assertThat(run.fallbackMatches())
                .anyMatch(f -> f.paymentIntentId().equals(p2.paymentIntentId()) && !f.ambiguous());
    }

    @Test
    void reconciliation_reportsUnreferencedFallbackMatchesSeparatelyAndFlagsSameAmountAmbiguity() {
        LocalDate bDate = LocalDate.of(2029, 5, 10);
        java.time.Instant settledAt = bDate.atTime(15, 0).atZone(ISTANBUL).toInstant();
        PropertyResponse prop = createProperty("AMB9-" + shortId(), new BigDecimal("5000.00"));

        ReservationResponse rRef = createHold(prop.id(), bDate.plusDays(1), bDate.plusDays(3), new BigDecimal("10000.00"));
        ReservationResponse rA = createHold(prop.id(), bDate.plusDays(4), bDate.plusDays(6), new BigDecimal("10000.00"));
        ReservationResponse rB = createHold(prop.id(), bDate.plusDays(7), bDate.plusDays(9), new BigDecimal("10000.00"));

        String refId = "EXACT-" + shortId();
        PaymentResponse pRef = payManual(rRef.id(), PaymentMethod.IBAN, new BigDecimal("5000.00"), refId);
        PaymentResponse pA = payManual(rA.id(), PaymentMethod.IBAN, new BigDecimal("3000.00"), null);
        PaymentResponse pB = payManual(rB.id(), PaymentMethod.IBAN, new BigDecimal("3000.00"), null);

        for (PaymentResponse p : List.of(pRef, pA, pB)) {
            jdbc.sql("UPDATE payment_intents SET settled_at = :ts WHERE id = :id")
                    .param("ts", java.sql.Timestamp.from(settledAt))
                    .param("id", p.paymentIntentId())
                    .update();
        }

        RunReconciliationRequest req = new RunReconciliationRequest(
                bDate,
                List.of(
                        new BankStatementItem(refId, new BigDecimal("5000.00"), "CREDIT"),
                        new BankStatementItem("BANK-UNK-A-" + shortId(), new BigDecimal("3000.00"), "CREDIT"),
                        new BankStatementItem("BANK-UNK-B-" + shortId(), new BigDecimal("3000.00"), "CREDIT")));

        ReconciliationRunResponse run = rest.postForEntity(
                "/api/v1/reconciliation/runs", req, ReconciliationRunResponse.class).getBody();
        assertThat(run).isNotNull();
        assertThat(run.matchedCount()).isEqualTo(1);
        assertThat(run.fallbackMatchedCount()).isEqualTo(2);
        assertThat(run.fallbackMatches()).hasSize(2);
        assertThat(run.fallbackMatches()).allMatch(f -> f.ambiguous());
        assertThat(run.mismatchCount()).isZero();

        ReconciliationRunResponse fetched = rest.getForObject(
                "/api/v1/reconciliation/runs/{runId}", ReconciliationRunResponse.class, run.runId());
        assertThat(fetched.matchedCount()).isEqualTo(1);
        assertThat(fetched.fallbackMatchedCount()).isEqualTo(2);
        assertThat(fetched.fallbackMatches()).hasSize(2);
        assertThat(fetched.fallbackMatches()).allMatch(f -> f.ambiguous());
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

    @Test
    void reschedule_paidInFullAgencyBookingWithHigherTotal_reversesAndReaccruesCommissionOnce() {
        PropertyResponse prop = createProperty("AGN9-" + shortId(), new BigDecimal("5000.00"));
        LocalDate start = LocalDate.now(ISTANBUL).plusDays(60);

        HttpHeaders hh = new HttpHeaders();
        hh.set("Idempotency-Key", "agn9-hold-" + UUID.randomUUID());
        ReservationResponse hold = rest.postForEntity(
                "/api/v1/reservations/holds",
                new HttpEntity<>(new CreateHoldRequest(
                        prop.id(), "Acente Misafir", "+905551112244", BookingChannel.AGENCY,
                        start, start.plusDays(2), new BigDecimal("0.10"), null, new BigDecimal("10000.00")), hh),
                ReservationResponse.class).getBody();
        assertThat(hold).isNotNull();

        PaymentResponse p1 = payManual(hold.id(), PaymentMethod.IBAN, new BigDecimal("10000.00"), null);
        assertThat(p1.reservationStatus()).isEqualTo(ReservationStatus.PAID_IN_FULL.name());

        // Extend 2 -> 4 nights (10,000 -> 20,000) -> reopens to CONFIRMED, reverses revenue & agency commission
        HttpHeaders rschH = new HttpHeaders();
        rschH.set("Idempotency-Key", "agn9-rsch-" + UUID.randomUUID());
        ReservationResponse extended = rest.postForEntity(
                "/api/v1/reservations/{id}/reschedule",
                new HttpEntity<>(new RescheduleReservationRequest(start, start.plusDays(4), new BigDecimal("20000.00")), rschH),
                ReservationResponse.class,
                hold.id()).getBody();
        assertThat(extended.status()).isEqualTo(ReservationStatus.CONFIRMED);

        // Pay remaining 10,000 -> PAID_IN_FULL again & commission accrued once for 20,000 (2,000.00)
        PaymentResponse p2 = payManual(hold.id(), PaymentMethod.CASH, new BigDecimal("10000.00"), null);
        assertThat(p2.reservationStatus()).isEqualTo(ReservationStatus.PAID_IN_FULL.name());

        TrialBalanceResponse tb = rest.getForObject("/api/v1/ledger/trial-balance", TrialBalanceResponse.class);
        assertThat(tb.balanced()).isTrue();

        BigDecimal revNet = netForReservation(hold.id(), "BOOKING_REVENUE", false);
        BigDecimal commNet = netForReservation(hold.id(), "AGENCY_COMMISSION", true);
        BigDecimal payableNet = netForReservation(hold.id(), "AGENCY_PAYABLE", false);
        assertThat(revNet).isEqualByComparingTo("20000.00");
        assertThat(commNet).isEqualByComparingTo("2000.00");
        assertThat(payableNet).isEqualByComparingTo("2000.00");
    }

    @Test
    void bankReference_enforcesPerTenantUniquenessWithClearErrorAllowsOtherTenantsAndValidates64CharLimit() {
        PropertyResponse prop = createProperty("REF9-" + shortId(), new BigDecimal("5000.00"));
        LocalDate base = LocalDate.now(ISTANBUL).plusDays(75);
        ReservationResponse r1 = createHold(prop.id(), base, base.plusDays(2), new BigDecimal("10000.00"));
        ReservationResponse r2 = createHold(prop.id(), base.plusDays(3), base.plusDays(5), new BigDecimal("10000.00"));
        ReservationResponse r3 = createHold(prop.id(), base.plusDays(6), base.plusDays(8), new BigDecimal("10000.00"));

        String sharedRef = "DEKONT-" + shortId();
        payManual(r1.id(), PaymentMethod.IBAN, new BigDecimal("1000.00"), sharedRef);

        // (a) Same tenant reusing the same bankReference -> 409 DUPLICATE_BANK_REFERENCE (not PAYMENT_IN_FLIGHT)
        HttpHeaders dupH = new HttpHeaders();
        dupH.set("Idempotency-Key", "ref9-dup-" + UUID.randomUUID());
        ResponseEntity<String> dupResp = rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(PaymentKind.PAYMENT, PaymentMethod.IBAN, new BigDecimal("1000.00"), sharedRef), dupH),
                String.class,
                r2.id());
        assertThat(dupResp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(dupResp.getBody()).contains("DUPLICATE_BANK_REFERENCE");

        // (b) Different tenant using the EXACT same bankReference -> 200 OK
        String t2Email = "tenant2-" + shortId().toLowerCase() + "@test.local";
        HttpHeaders anon = new HttpHeaders();
        anon.set("X-Test-Anonymous", "true");
        ResponseEntity<AuthResponse> regResp = rest.postForEntity(
                "/api/v1/auth/register",
                new HttpEntity<>(new RegisterOperatorRequest(
                        "T2 Villa " + shortId(), "Op Two", t2Email, "SecurePass123!",
                        "+905559990001", "TR200006200000000099998888", "Op Two"), anon),
                AuthResponse.class);
        assertThat(regResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        HttpHeaders t2Headers = new HttpHeaders();
        t2Headers.setBearerAuth(regResp.getBody().accessToken());
        t2Headers.set("X-Test-Anonymous", "true");

        PropertyResponse t2Prop = rest.postForEntity(
                "/api/v1/properties",
                new HttpEntity<>(new CreatePropertyRequest(
                        "T2P-" + shortId(), "T2 Villa", "Sapanca", 4, new BigDecimal("5000.00"), new BigDecimal("0.30")), t2Headers),
                PropertyResponse.class).getBody();
        HttpHeaders t2HoldH = new HttpHeaders();
        t2HoldH.setBearerAuth(regResp.getBody().accessToken());
        t2HoldH.set("X-Test-Anonymous", "true");
        t2HoldH.set("Idempotency-Key", "t2-hold-" + UUID.randomUUID());
        ReservationResponse t2Hold = rest.postForEntity(
                "/api/v1/reservations/holds",
                new HttpEntity<>(new CreateHoldRequest(
                        t2Prop.id(), "T2 Guest", "+905559990002", BookingChannel.WHATSAPP,
                        base, base.plusDays(2), null, null, new BigDecimal("10000.00")), t2HoldH),
                ReservationResponse.class).getBody();
        HttpHeaders t2PayH = new HttpHeaders();
        t2PayH.setBearerAuth(regResp.getBody().accessToken());
        t2PayH.set("X-Test-Anonymous", "true");
        t2PayH.set("Idempotency-Key", "t2-pay-" + UUID.randomUUID());
        ResponseEntity<PaymentResponse> t2Pay = rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(PaymentKind.PAYMENT, PaymentMethod.IBAN, new BigDecimal("1000.00"), sharedRef), t2PayH),
                PaymentResponse.class,
                t2Hold.id());
        assertThat(t2Pay.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(t2Pay.getBody().providerTxId()).isEqualTo(sharedRef);

        // (c) 65-character bankReference -> 422 VALIDATION_ERROR (not 500 DATABASE_ERROR)
        HttpHeaders longH = new HttpHeaders();
        longH.set("Idempotency-Key", "ref9-long-" + UUID.randomUUID());
        ResponseEntity<String> longResp = rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(
                        PaymentKind.PAYMENT, PaymentMethod.IBAN, new BigDecimal("1000.00"), "R".repeat(65)), longH),
                String.class,
                r3.id());
        assertThat(longResp.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(longResp.getBody()).contains("VALIDATION_ERROR");
    }

    @Test
    void icalSync_ignoresOwnExportedVillagovLocalUidsWithoutConflictOrOutboxSpam() throws Exception {
        PropertyResponse prop = createProperty("ECHO-" + shortId(), new BigDecimal("6000.00"));
        LocalDate start = LocalDate.now(ISTANBUL).plusDays(90);
        createHold(prop.id(), start, start.plusDays(3), null);

        // Export our own public .ics feed
        HttpHeaders anon = new HttpHeaders();
        anon.set("X-Test-Anonymous", "true");
        String exportedIcs = rest.exchange(
                "/api/v1/public/properties/{token}/calendar.ics",
                HttpMethod.GET,
                new HttpEntity<>(null, anon),
                String.class,
                prop.icalToken()).getBody();
        assertThat(exportedIcs).contains("@villagov.local");

        // Serve that exact exported .ics back as an external feed (echo loop)
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/echo.ics", exchange -> {
            byte[] bytes = exportedIcs.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/calendar");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/echo.ics";
            IcalFeedResponse feed = rest.postForEntity(
                    "/api/v1/properties/{id}/ical-feeds",
                    new CreateIcalFeedRequest("EchoFeed", url),
                    IcalFeedResponse.class,
                    prop.id()).getBody();

            IcalSyncResultResponse synced = rest.postForEntity(
                    "/api/v1/properties/{id}/ical-feeds/{fid}/sync",
                    null,
                    IcalSyncResultResponse.class,
                    prop.id(),
                    feed.id()).getBody();
            assertThat(synced.importedCount()).isZero();
            assertThat(synced.skippedConflicts()).isZero();
            assertThat(synced.feed().skippedConflicts()).isZero();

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
            assertThat(outboxCount).isZero();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void bankReference_canBeReusedAfterReversal_whileKeepingOriginalAuditReference() {
        PropertyResponse prop = createProperty("REU-" + shortId(), new BigDecimal("5000.00"));
        LocalDate base = LocalDate.now(ISTANBUL).plusDays(110);
        ReservationResponse r1 = createHold(prop.id(), base, base.plusDays(2), new BigDecimal("10000.00"));
        ReservationResponse r2 = createHold(prop.id(), base.plusDays(3), base.plusDays(5), new BigDecimal("10000.00"));
        ReservationResponse r3 = createHold(prop.id(), base.plusDays(6), base.plusDays(8), new BigDecimal("10000.00"));

        String ref = "EFT-REUSE-" + shortId();
        PaymentResponse wrongPay = payManual(r1.id(), PaymentMethod.IBAN, new BigDecimal("2500.00"), ref);
        assertThat(wrongPay.providerTxId()).isEqualTo(ref);

        reversePayment(r1.id(), wrongPay.paymentIntentId(), "Yanlis rezervasyona girildi");

        // Original payment intent MUST still preserve provider_tx_id for audit
        String origRefInDb = jdbc.sql("SELECT provider_tx_id FROM payment_intents WHERE id = :id")
                .param("id", wrongPay.paymentIntentId())
                .query(String.class)
                .single();
        assertThat(origRefInDb).isEqualTo(ref);

        // Reusing the same reference on the correct reservation MUST succeed
        HttpHeaders reuseH = new HttpHeaders();
        reuseH.set("Idempotency-Key", "reu-ok-" + UUID.randomUUID());
        ResponseEntity<PaymentResponse> reuseResp = rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(PaymentKind.PAYMENT, PaymentMethod.IBAN, new BigDecimal("2500.00"), ref), reuseH),
                PaymentResponse.class,
                r2.id());
        assertThat(reuseResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(reuseResp.getBody().providerTxId()).isEqualTo(ref);

        // Reusing the now-active reference on a third reservation MUST still fail with DUPLICATE_BANK_REFERENCE
        HttpHeaders dupH = new HttpHeaders();
        dupH.set("Idempotency-Key", "reu-dup-" + UUID.randomUUID());
        ResponseEntity<String> dupResp = rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(PaymentKind.PAYMENT, PaymentMethod.IBAN, new BigDecimal("2500.00"), ref), dupH),
                String.class,
                r3.id());
        assertThat(dupResp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(dupResp.getBody()).contains("DUPLICATE_BANK_REFERENCE");
    }

    @Test
    void icalSync_partialOverlapBlocksRemainingFreeNightsAndReportsConflict() throws Exception {
        PropertyResponse prop = createProperty("PART-" + shortId(), new BigDecimal("6000.00"));
        LocalDate d10 = LocalDate.now(ISTANBUL).plusDays(120);
        // Active reservation occupies [d10, d10+1)
        createHold(prop.id(), d10, d10.plusDays(1), null);

        // External iCal covers [d10, d10+5) -> partial overlap on first night; [d10+1, d10+5) MUST be blocked!
        String ics = buildSingleEventIcs("partial-uid-1", d10, d10.plusDays(5), "External Stay");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/partial.ics", exchange -> {
            byte[] bytes = ics.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/calendar");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/partial.ics";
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
            assertThat(synced.skippedConflicts()).isEqualTo(1);
            assertThat(synced.importedCount()).isEqualTo(1);

            // Remaining free sub-range [d10+2, d10+4) MUST be blocked against new Villagov holds
            HttpHeaders h = new HttpHeaders();
            h.set("Idempotency-Key", "part-hold-" + UUID.randomUUID());
            ResponseEntity<String> blockedResp = rest.postForEntity(
                    "/api/v1/reservations/holds",
                    new HttpEntity<>(new CreateHoldRequest(
                            prop.id(), "Attempt", "+905551112299", BookingChannel.WHATSAPP,
                            d10.plusDays(2), d10.plusDays(4), null, null, null), h),
                    String.class);
            assertThat(blockedResp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void icalSync_deduplicatesUnchangedConflictOutboxEvents_andDoesNotCountFeedVsFeedAsReservationConflict() throws Exception {
        // (a) Syncing the same reservation conflict twice produces ONLY 1 outbox event
        PropertyResponse p1 = createProperty("DEDP-" + shortId(), new BigDecimal("6000.00"));
        LocalDate d = LocalDate.now(ISTANBUL).plusDays(140);
        createHold(p1.id(), d, d.plusDays(2), null);

        String conflictIcs = buildSingleEventIcs("dedup-uid-1", d, d.plusDays(2), "Conflict");
        String sharedIcs = buildSingleEventIcs("shared-uid-1", d.plusDays(10), d.plusDays(13), "Shared");

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/conflict.ics", exchange -> {
            byte[] bytes = conflictIcs.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/calendar");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.createContext("/shared.ics", exchange -> {
            byte[] bytes = sharedIcs.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/calendar");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            IcalFeedResponse feed = rest.postForEntity(
                    "/api/v1/properties/{id}/ical-feeds",
                    new CreateIcalFeedRequest("Airbnb", "http://127.0.0.1:" + port + "/conflict.ics"),
                    IcalFeedResponse.class,
                    p1.id()).getBody();

            rest.postForEntity("/api/v1/properties/{id}/ical-feeds/{fid}/sync", null, IcalSyncResultResponse.class, p1.id(), feed.id());
            rest.postForEntity("/api/v1/properties/{id}/ical-feeds/{fid}/sync", null, IcalSyncResultResponse.class, p1.id(), feed.id());

            Integer dedupCount = jdbc.sql("""
                    SELECT COUNT(*) FROM outbox_events
                     WHERE tenant_id = :tid
                       AND aggregate_id = :pid
                       AND event_type = 'ICAL_SYNC_CONFLICT_DETECTED'
                    """)
                    .param("tid", DEFAULT_TEST_TENANT_ID)
                    .param("pid", p1.id())
                    .query(Integer.class)
                    .single();
            assertThat(dedupCount).isEqualTo(1);

            // (b) Two external feeds returning the SAME free dates do NOT count as reservation conflicts
            PropertyResponse p2 = createProperty("FVF-" + shortId(), new BigDecimal("6000.00"));
            IcalFeedResponse airbnb = rest.postForEntity(
                    "/api/v1/properties/{id}/ical-feeds",
                    new CreateIcalFeedRequest("Airbnb", "http://127.0.0.1:" + port + "/shared.ics"),
                    IcalFeedResponse.class,
                    p2.id()).getBody();
            IcalFeedResponse booking = rest.postForEntity(
                    "/api/v1/properties/{id}/ical-feeds",
                    new CreateIcalFeedRequest("Booking", "http://127.0.0.1:" + port + "/shared.ics"),
                    IcalFeedResponse.class,
                    p2.id()).getBody();

            IcalSyncResultResponse s1 = rest.postForEntity(
                    "/api/v1/properties/{id}/ical-feeds/{fid}/sync", null, IcalSyncResultResponse.class, p2.id(), airbnb.id()).getBody();
            IcalSyncResultResponse s2 = rest.postForEntity(
                    "/api/v1/properties/{id}/ical-feeds/{fid}/sync", null, IcalSyncResultResponse.class, p2.id(), booking.id()).getBody();

            assertThat(s1.importedCount()).isEqualTo(1);
            assertThat(s1.skippedConflicts()).isZero();
            assertThat(s2.skippedConflicts()).isZero();

            Integer fvfOutbox = jdbc.sql("""
                    SELECT COUNT(*) FROM outbox_events
                     WHERE tenant_id = :tid
                       AND aggregate_id = :pid
                       AND event_type = 'ICAL_SYNC_CONFLICT_DETECTED'
                    """)
                    .param("tid", DEFAULT_TEST_TENANT_ID)
                    .param("pid", p2.id())
                    .query(Integer.class)
                    .single();
            assertThat(fvfOutbox).isZero();
        } finally {
            server.stop(0);
        }
    }

    private BigDecimal netForReservation(UUID reservationId, String accountCode, boolean debitMinusCredit) {
        String expr = debitMinusCredit ? "l.debit_try - l.credit_try" : "l.credit_try - l.debit_try";
        return jdbc.sql("""
                SELECT COALESCE(SUM(%s), 0.00)
                  FROM ledger_entries e
                  JOIN ledger_lines l ON l.entry_id = e.id
                  JOIN ledger_accounts a ON a.id = l.account_id
                 WHERE e.tenant_id = :tid
                   AND e.reservation_id = :resId
                   AND a.code = :code
                """.formatted(expr))
                .param("tid", DEFAULT_TEST_TENANT_ID)
                .param("resId", reservationId)
                .param("code", accountCode)
                .query(BigDecimal.class)
                .single();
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
