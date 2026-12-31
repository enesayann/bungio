package com.villagov;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import com.villagov.block.BlockDtos.BlockResponse;
import com.villagov.block.BlockDtos.CreateBlockRequest;
import com.villagov.block.BlockRepository;
import com.villagov.common.ApiException;
import com.villagov.finance.FinanceDtos.CreateExpenseRequest;
import com.villagov.finance.FinanceDtos.ExpenseResponse;
import com.villagov.finance.FinanceDtos.FinanceSummaryResponse;
import com.villagov.ical.IcalDtos.CreateIcalFeedRequest;
import com.villagov.ical.IcalDtos.IcalFeedResponse;
import com.villagov.ical.IcalDtos.IcalSyncResultResponse;
import com.villagov.ical.IcalSyncService;
import com.villagov.ledger.LedgerDtos.TrialBalanceResponse;
import com.villagov.outbox.OutboxService;
import com.villagov.payment.PaymentDtos.PayReservationRequest;
import com.villagov.payment.PaymentDtos.PaymentResponse;
import com.villagov.payment.PaymentDtos.ReversePaymentRequest;
import com.villagov.payment.PaymentKind;
import com.villagov.payment.PaymentMethod;
import com.villagov.payment.PaymentStatus;
import com.villagov.property.AvailabilityCacheService;
import com.villagov.property.PropertyDtos.AvailablePropertiesResponse;
import com.villagov.property.PropertyDtos.CreatePriceOverrideRequest;
import com.villagov.property.PropertyDtos.CreatePropertyRequest;
import com.villagov.property.PropertyDtos.HousekeepingUpdateRequest;
import com.villagov.property.PropertyDtos.PriceOverrideResponse;
import com.villagov.property.PropertyDtos.PriceQuoteResponse;
import com.villagov.property.PropertyDtos.PropertyResponse;
import com.villagov.property.PropertyRepository;
import com.villagov.reservation.BookingChannel;
import com.villagov.reservation.ReservationDtos.CreateHoldRequest;
import com.villagov.reservation.ReservationDtos.RescheduleReservationRequest;
import com.villagov.reservation.ReservationDtos.ReservationResponse;
import com.villagov.reservation.ReservationRepository;
import com.villagov.reservation.ReservationStatus;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

@TestPropertySource(properties = {
    "villagov.payment.bank-gateway-enabled=false",
    "villagov.ical.allow-local-urls=true"
})
class FourPacksIntegrationTest extends AbstractIntegrationTest {

    private static final ZoneId ISTANBUL = ZoneId.of("Europe/Istanbul");
    private static final DateTimeFormatter ICS_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");

    @Autowired
    private PropertyRepository propertyRepository;

    @Autowired
    private BlockRepository blockRepository;

    @Autowired
    private ReservationRepository reservationRepository;

    @Autowired
    private AvailabilityCacheService availabilityCache;

    @Autowired
    private OutboxService outboxService;

    @Autowired
    private TransactionTemplate txTemplate;

    @Test
    void pack1_manualBlocksGuardHoldsAndReschedule_andRescheduleUpdatesDatesAndTotal() {
        PropertyResponse prop = createProperty("BLK-" + shortId(), new BigDecimal("5000.00"), null);
        LocalDate base = LocalDate.now(ISTANBUL).plusDays(20);

        // 1. Create manual block [base, base+3)
        ResponseEntity<BlockResponse> blkResp = rest.postForEntity(
                "/api/v1/blocks",
                new CreateBlockRequest(prop.id(), base, base.plusDays(3), "Tadilat"),
                BlockResponse.class);
        assertThat(blkResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        BlockResponse block = blkResp.getBody();
        assertThat(block).isNotNull();

        // 2. Overlapping hold rejected (409)
        ResponseEntity<String> blockedHold = tryCreateHold(prop.id(), base.plusDays(1), base.plusDays(4), null);
        assertThat(blockedHold.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        // 3. Create hold outside block [base+5, base+7)
        ReservationResponse hold = createHold(prop.id(), base.plusDays(5), base.plusDays(7), null);

        // 4. Block over active reservation rejected (409)
        ResponseEntity<String> blkOverRes = rest.postForEntity(
                "/api/v1/blocks",
                new CreateBlockRequest(prop.id(), base.plusDays(5), base.plusDays(6), "Aile"),
                String.class);
        assertThat(blkOverRes.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        // 5. Reschedule into blocked range rejected (409)
        HttpHeaders rsBad = new HttpHeaders();
        rsBad.set("Idempotency-Key", "rs-bad-" + UUID.randomUUID());
        ResponseEntity<String> resBad = rest.postForEntity(
                "/api/v1/reservations/{id}/reschedule",
                new HttpEntity<>(new RescheduleReservationRequest(base.plusDays(1), base.plusDays(4), null), rsBad),
                String.class,
                hold.id());
        assertThat(resBad.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        // 6. Reschedule to open range [base+8, base+11) with new total succeeds
        HttpHeaders rsOk = new HttpHeaders();
        rsOk.set("Idempotency-Key", "rs-ok-" + UUID.randomUUID());
        ResponseEntity<ReservationResponse> resOk = rest.postForEntity(
                "/api/v1/reservations/{id}/reschedule",
                new HttpEntity<>(new RescheduleReservationRequest(base.plusDays(8), base.plusDays(11), new BigDecimal("14000.00")), rsOk),
                ReservationResponse.class,
                hold.id());
        assertThat(resOk.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resOk.getBody().checkIn()).isEqualTo(base.plusDays(8));
        assertThat(resOk.getBody().checkOut()).isEqualTo(base.plusDays(11));
        assertThat(resOk.getBody().totalAmountTry()).isEqualByComparingTo("14000.00");

        // 7. Delete block -> previously blocked dates become bookable
        rest.delete("/api/v1/blocks/{id}", block.id());
        ReservationResponse afterDelete = createHold(prop.id(), base, base.plusDays(2), null);
        assertThat(afterDelete.status()).isEqualTo(ReservationStatus.HOLD);
    }

    @Test
    void pack2a_dynamicPricing_combinesWeekdayWeekendAndOverrideRates() {
        PropertyResponse prop = createProperty("PRC-" + shortId(), new BigDecimal("4000.00"), new BigDecimal("7000.00"));
        // Find next Thursday so stay covers Thu (weekday=4000), Fri (weekend=7000), Sat (override=10000), Sun (weekday=4000)
        LocalDate thu = LocalDate.now(ISTANBUL).plusDays(14);
        while (thu.getDayOfWeek() != DayOfWeek.THURSDAY) {
            thu = thu.plusDays(1);
        }
        LocalDate sat = thu.plusDays(2);
        LocalDate mon = thu.plusDays(4);

        ResponseEntity<PriceOverrideResponse> ov = rest.postForEntity(
                "/api/v1/properties/{id}/price-overrides",
                new CreatePriceOverrideRequest(sat, sat.plusDays(1), new BigDecimal("10000.00"), "Bayram"),
                PriceOverrideResponse.class,
                prop.id());
        assertThat(ov.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        // 4000 + 7000 + 10000 + 4000 = 25000
        PriceQuoteResponse quote = rest.getForObject(
                "/api/v1/properties/{id}/quote?checkIn={in}&checkOut={out}",
                PriceQuoteResponse.class,
                prop.id(),
                thu,
                mon);
        assertThat(quote.nights()).isEqualTo(4);
        assertThat(quote.totalAmountTry()).isEqualByComparingTo("25000.00");
        assertThat(quote.usesDynamicPricing()).isTrue();

        AvailablePropertiesResponse avail = rest.getForObject(
                "/api/v1/properties/available?checkIn={in}&checkOut={out}",
                AvailablePropertiesResponse.class,
                thu,
                mon);
        assertThat(avail.properties())
                .filteredOn(p -> p.id().equals(prop.id()))
                .first()
                .extracting(p -> p.suggestedTotalTry())
                .satisfies(total -> assertThat(total).isEqualByComparingTo("25000.00"));

        ReservationResponse hold = createHold(prop.id(), thu, mon, null);
        assertThat(hold.totalAmountTry()).isEqualByComparingTo("25000.00");
    }

    @Test
    void pack2b_paymentReversal_reopensHoldBalancesLedgerAndAllowsRePayment() {
        PropertyResponse prop = createProperty("REV-" + shortId(), new BigDecimal("5000.00"), null);
        LocalDate in = LocalDate.now(ISTANBUL).plusDays(25);
        ReservationResponse hold = createHold(prop.id(), in, in.plusDays(2), new BigDecimal("10000.00"));

        // Pay full amount (HOLD -> PAID_IN_FULL)
        HttpHeaders payH = new HttpHeaders();
        payH.set("Idempotency-Key", "rev-pay1-" + UUID.randomUUID());
        PaymentResponse paid = rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(PaymentMethod.IBAN, new BigDecimal("10000.00")), payH),
                PaymentResponse.class,
                hold.id()).getBody();
        assertThat(paid.reservationStatus()).isEqualTo(ReservationStatus.PAID_IN_FULL.name());

        // Reverse mistaken payment -> back to HOLD, paid=0, remaining=10000
        HttpHeaders revH = new HttpHeaders();
        revH.set("Idempotency-Key", "rev-do-" + UUID.randomUUID());
        ResponseEntity<PaymentResponse> reversed = rest.postForEntity(
                "/api/v1/reservations/{id}/payments/{pid}/reverse",
                new HttpEntity<>(new ReversePaymentRequest("Yanlis tutar"), revH),
                PaymentResponse.class,
                hold.id(),
                paid.paymentIntentId());
        assertThat(reversed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(reversed.getBody().kind()).isEqualTo(PaymentKind.REVERSAL);
        assertThat(reversed.getBody().reservationStatus()).isEqualTo(ReservationStatus.HOLD.name());

        ReservationResponse afterRev = rest.getForObject("/api/v1/reservations/{id}",
                com.villagov.reservation.ReservationDtos.ReservationDetailResponse.class, hold.id()).reservation();
        assertThat(afterRev.status()).isEqualTo(ReservationStatus.HOLD);
        assertThat(afterRev.paidAmountTry()).isEqualByComparingTo("0.00");
        assertThat(afterRev.remainingAmountTry()).isEqualByComparingTo("10000.00");

        // Double reversal rejected: when reservation is back to HOLD it returns INVALID_RESERVATION_STATE;
        // also test PAYMENT_ALREADY_REVERSED while reservation remains CONFIRMED (split payment).
        HttpHeaders revH2 = new HttpHeaders();
        revH2.set("Idempotency-Key", "rev-dup-" + UUID.randomUUID());
        ResponseEntity<String> dupRev = rest.postForEntity(
                "/api/v1/reservations/{id}/payments/{pid}/reverse",
                new HttpEntity<>(new ReversePaymentRequest("Tekrar"), revH2),
                String.class,
                hold.id(),
                paid.paymentIntentId());
        assertThat(dupRev.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(dupRev.getBody()).contains("INVALID_RESERVATION_STATE");

        // Split payment: pay 4000 + 6000 -> reverse 4000 (stays CONFIRMED) -> double reverse -> PAYMENT_ALREADY_REVERSED
        HttpHeaders p1H = new HttpHeaders();
        p1H.set("Idempotency-Key", "rev-s1-" + UUID.randomUUID());
        PaymentResponse p1 = rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(PaymentMethod.IBAN, new BigDecimal("4000.00")), p1H),
                PaymentResponse.class,
                hold.id()).getBody();
        HttpHeaders p2H = new HttpHeaders();
        p2H.set("Idempotency-Key", "rev-s2-" + UUID.randomUUID());
        PaymentResponse p2 = rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(PaymentMethod.POS, new BigDecimal("6000.00")), p2H),
                PaymentResponse.class,
                hold.id()).getBody();
        assertThat(p2.reservationStatus()).isEqualTo(ReservationStatus.PAID_IN_FULL.name());

        HttpHeaders revS1 = new HttpHeaders();
        revS1.set("Idempotency-Key", "rev-rs1-" + UUID.randomUUID());
        PaymentResponse revResp1 = rest.postForEntity(
                "/api/v1/reservations/{id}/payments/{pid}/reverse",
                new HttpEntity<>(new ReversePaymentRequest("Ilk odeme iptali"), revS1),
                PaymentResponse.class,
                hold.id(),
                p1.paymentIntentId()).getBody();
        assertThat(revResp1.reservationStatus()).isEqualTo(ReservationStatus.CONFIRMED.name());

        HttpHeaders revS1Dup = new HttpHeaders();
        revS1Dup.set("Idempotency-Key", "rev-rs1-dup-" + UUID.randomUUID());
        ResponseEntity<String> alreadyRev = rest.postForEntity(
                "/api/v1/reservations/{id}/payments/{pid}/reverse",
                new HttpEntity<>(new ReversePaymentRequest("Tekrar"), revS1Dup),
                String.class,
                hold.id(),
                p1.paymentIntentId());
        assertThat(alreadyRev.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(alreadyRev.getBody()).contains("PAYMENT_ALREADY_REVERSED");

        // Re-pay missing 4000 -> PAID_IN_FULL again & revenue re-recognized cleanly
        HttpHeaders repayH = new HttpHeaders();
        repayH.set("Idempotency-Key", "rev-pay2-" + UUID.randomUUID());
        PaymentResponse repaid = rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(PaymentMethod.CASH, new BigDecimal("4000.00")), repayH),
                PaymentResponse.class,
                hold.id()).getBody();
        assertThat(repaid.reservationStatus()).isEqualTo(ReservationStatus.PAID_IN_FULL.name());

        TrialBalanceResponse tb = rest.getForObject("/api/v1/ledger/trial-balance", TrialBalanceResponse.class);
        assertThat(tb.balanced()).isTrue();
    }

    @Test
    void pack3_icalExportAndImportSync_blocksDatesWithoutPiiAndBlocksSsrf() throws Exception {
        PropertyResponse prop = createProperty("ICL-" + shortId(), new BigDecimal("6000.00"), null);
        LocalDate resStart = LocalDate.now(ISTANBUL).plusDays(30);
        createHold(prop.id(), resStart, resStart.plusDays(2), null);

        // 1. Export public .ics (no guest name/phone)
        HttpHeaders anon = new HttpHeaders();
        anon.set("X-Test-Anonymous", "true");
        ResponseEntity<String> exportResp = rest.exchange(
                "/api/v1/public/properties/{token}/calendar.ics",
                HttpMethod.GET,
                new HttpEntity<>(null, anon),
                String.class,
                prop.icalToken());
        assertThat(exportResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(exportResp.getBody()).contains("BEGIN:VCALENDAR", "SUMMARY:Reserved");
        assertThat(exportResp.getBody()).doesNotContain("Test Misafir", "+905551112233");

        // 2. Serve fake Airbnb iCal feed with 1 open event + 1 overlapping event
        LocalDate extStart = resStart.plusDays(5);
        LocalDate extEnd = extStart.plusDays(3);
        String ics = "BEGIN:VCALENDAR\r\n"
                + "VERSION:2.0\r\n"
                + "BEGIN:VEVENT\r\n"
                + "UID:airbnb-open-1\r\n"
                + "DTSTART;VALUE=DATE:" + ICS_DATE.format(extStart) + "\r\n"
                + "DTEND;VALUE=DATE:" + ICS_DATE.format(extEnd) + "\r\n"
                + "SUMMARY:Reserved\r\n"
                + "END:VEVENT\r\n"
                + "BEGIN:VEVENT\r\n"
                + "UID:airbnb-conflict-1\r\n"
                + "DTSTART;VALUE=DATE:" + ICS_DATE.format(resStart) + "\r\n"
                + "DTEND;VALUE=DATE:" + ICS_DATE.format(resStart.plusDays(1)) + "\r\n"
                + "SUMMARY:Conflict\r\n"
                + "END:VEVENT\r\n"
                + "END:VCALENDAR\r\n";

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/airbnb.ics", exchange -> {
            byte[] bytes = ics.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/calendar");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/airbnb.ics";
            IcalFeedResponse feed = rest.postForEntity(
                    "/api/v1/properties/{id}/ical-feeds",
                    new CreateIcalFeedRequest("Airbnb", url),
                    IcalFeedResponse.class,
                    prop.id()).getBody();
            assertThat(feed).isNotNull();

            IcalSyncResultResponse synced = rest.postForEntity(
                    "/api/v1/properties/{id}/ical-feeds/{fid}/sync",
                    null,
                    IcalSyncResultResponse.class,
                    prop.id(),
                    feed.id()).getBody();
            assertThat(synced.importedCount()).isEqualTo(1);
            assertThat(synced.skippedConflicts()).isEqualTo(1);

            // Imported event blocks new Villagov hold
            ResponseEntity<String> blocked = tryCreateHold(prop.id(), extStart, extStart.plusDays(1), null);
            assertThat(blocked.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

            // Delete feed cleans up imported block
            rest.delete("/api/v1/properties/{id}/ical-feeds/{fid}", prop.id(), feed.id());
            ReservationResponse unblocked = createHold(prop.id(), extStart, extStart.plusDays(1), null);
            assertThat(unblocked.status()).isEqualTo(ReservationStatus.HOLD);
        } finally {
            server.stop(0);
        }

        // 3. SSRF guard when allowLocalUrls=false blocks metadata/private/CGNAT/IPv6 URLs
        IcalSyncService strictService = new IcalSyncService(
                jdbc, propertyRepository, blockRepository, reservationRepository, availabilityCache,
                outboxService, txTemplate, Clock.systemUTC(), ISTANBUL, false, false);
        for (String blockedUrl : List.of(
                "http://169.254.169.254/latest/meta-data/",
                "https://127.0.0.1/cal.ics",
                "https://10.0.0.1/cal.ics",
                "https://100.64.0.1/cal.ics",
                "https://[fc00::1]/cal.ics")) {
            assertThatThrownBy(() -> strictService.validateFeedUrl(blockedUrl))
                    .isInstanceOf(ApiException.class)
                    .extracting("code")
                    .isEqualTo("ICAL_URL_NOT_ALLOWED");
        }
    }

    @Test
    void pack4_housekeepingExpensesFinanceSummaryAndCsvSanitization() {
        PropertyResponse prop = createProperty("FIN-" + shortId(), new BigDecimal("8000.00"), null);

        // Housekeeping status update
        ResponseEntity<PropertyResponse> hk = rest.exchange(
                "/api/v1/properties/{id}/housekeeping",
                HttpMethod.PATCH,
                new HttpEntity<>(new HousekeepingUpdateRequest("NEEDS_CLEANING")),
                PropertyResponse.class,
                prop.id());
        assertThat(hk.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(hk.getBody().housekeepingStatus()).isEqualTo("NEEDS_CLEANING");

        // Record an expense with a CSV formula-injection attempt in description
        LocalDate today = LocalDate.now(ISTANBUL);
        String month = YearMonth.from(today).toString();
        ResponseEntity<ExpenseResponse> expResp = rest.postForEntity(
                "/api/v1/finance/expenses",
                new CreateExpenseRequest(
                        prop.businessId(), prop.id(), today, "CLEANING", new BigDecimal("750.00"), "=SUM(1,2) Temizlik"),
                ExpenseResponse.class);
        assertThat(expResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        FinanceSummaryResponse summary = rest.getForObject(
                "/api/v1/finance/summary?month={m}&businessId={b}",
                FinanceSummaryResponse.class,
                month,
                prop.businessId());
        assertThat(summary.totalExpensesTry()).isGreaterThanOrEqualTo(new BigDecimal("750.00"));
        assertThat(summary.byProperty()).anyMatch(b -> b.propertyId().equals(prop.id()));

        ResponseEntity<String> csvResp = rest.getForEntity(
                "/api/v1/finance/export.csv?month={m}&businessId={b}",
                String.class,
                month,
                prop.businessId());
        assertThat(csvResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(csvResp.getBody()).startsWith("\uFEFF");
        assertThat(csvResp.getBody()).contains("\"'=SUM(1,2) Temizlik\"");

        rest.delete("/api/v1/finance/expenses/{id}", expResp.getBody().id());
    }

    private PropertyResponse createProperty(String code, BigDecimal rate, BigDecimal weekendRate) {
        CreatePropertyRequest req = new CreatePropertyRequest(
                code, "Villa " + code, "Sapanca", 4, rate, new BigDecimal("0.30"), null, null, null, weekendRate);
        ResponseEntity<PropertyResponse> resp = rest.postForEntity("/api/v1/properties", req, PropertyResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }

    private ReservationResponse createHold(UUID propId, LocalDate in, LocalDate out, BigDecimal total) {
        HttpHeaders h = new HttpHeaders();
        h.set("Idempotency-Key", "fp-hold-" + UUID.randomUUID());
        CreateHoldRequest req = new CreateHoldRequest(
                propId, "Test Misafir", "+905551112233", BookingChannel.WHATSAPP, in, out, null, null, total);
        ResponseEntity<ReservationResponse> resp = rest.postForEntity(
                "/api/v1/reservations/holds", new HttpEntity<>(req, h), ReservationResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }

    private ResponseEntity<String> tryCreateHold(UUID propId, LocalDate in, LocalDate out, BigDecimal total) {
        HttpHeaders h = new HttpHeaders();
        h.set("Idempotency-Key", "fp-try-" + UUID.randomUUID());
        CreateHoldRequest req = new CreateHoldRequest(
                propId, "Test Misafir", "+905551112233", BookingChannel.WHATSAPP, in, out, null, null, total);
        return rest.postForEntity("/api/v1/reservations/holds", new HttpEntity<>(req, h), String.class);
    }

    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    }
}
