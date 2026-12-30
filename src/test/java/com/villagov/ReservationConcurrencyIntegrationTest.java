package com.villagov;

import static org.assertj.core.api.Assertions.assertThat;

import com.villagov.property.PropertyDtos.AvailabilityResponse;
import com.villagov.property.PropertyDtos.CreatePropertyRequest;
import com.villagov.property.PropertyDtos.PropertyResponse;
import com.villagov.reservation.BookingChannel;
import com.villagov.reservation.HoldExpirySweeper;
import com.villagov.reservation.ReservationDtos.CreateHoldRequest;
import com.villagov.reservation.ReservationDtos.ReservationResponse;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class ReservationConcurrencyIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private HoldExpirySweeper holdExpirySweeper;

    @Test
    void fiftyConcurrentOverlappingHolds_produceExactlyOneReservationAndFortyNineConflicts() throws Exception {
        PropertyResponse property = createProperty("RACE-" + UUID.randomUUID().toString().substring(0, 8));

        int threads = 50;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ResponseEntity<String>>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            final int idx = i;
            Callable<ResponseEntity<String>> task = () -> {
                ready.countDown();
                start.await();
                HttpHeaders headers = new HttpHeaders();
                headers.set("Idempotency-Key", "overlap-" + property.id() + "-" + idx);
                CreateHoldRequest req = new CreateHoldRequest(
                        property.id(),
                        "Misafir " + idx,
                        "+9055510000" + String.format("%02d", idx),
                        BookingChannel.WHATSAPP,
                        LocalDate.of(2027, 7, 10),
                        LocalDate.of(2027, 7, 12),
                        null);
                return rest.postForEntity("/api/v1/reservations/holds", new HttpEntity<>(req, headers), String.class);
            };
            futures.add(pool.submit(task));
        }

        ready.await();
        start.countDown();

        int created = 0;
        int conflicts = 0;
        for (Future<ResponseEntity<String>> f : futures) {
            int code = f.get().getStatusCode().value();
            if (code == HttpStatus.CREATED.value()) {
                created++;
            } else if (code == HttpStatus.CONFLICT.value()) {
                conflicts++;
            }
        }
        pool.shutdown();

        assertThat(created).isEqualTo(1);
        assertThat(conflicts).isEqualTo(threads - 1);

        // Adjacent check-in on check-out day [2027-07-12, 2027-07-14) MUST succeed (half-open daterange)
        HttpHeaders adjHeaders = new HttpHeaders();
        adjHeaders.set("Idempotency-Key", "adj-" + property.id());
        CreateHoldRequest adjReq = new CreateHoldRequest(
                property.id(), "Sonraki Misafir", "+905559998877", BookingChannel.WEB,
                LocalDate.of(2027, 7, 12), LocalDate.of(2027, 7, 14), null);
        ResponseEntity<ReservationResponse> adjResp = rest.postForEntity(
                "/api/v1/reservations/holds", new HttpEntity<>(adjReq, adjHeaders), ReservationResponse.class);
        assertThat(adjResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        // Redis availability cache check: first call DB (cached=false), second call Redis (cached=true)
        AvailabilityResponse av1 = rest.getForObject(
                "/api/v1/properties/{id}/availability?from=2027-07-09&to=2027-07-15",
                AvailabilityResponse.class, property.id());
        AvailabilityResponse av2 = rest.getForObject(
                "/api/v1/properties/{id}/availability?from=2027-07-09&to=2027-07-15",
                AvailabilityResponse.class, property.id());
        assertThat(av1.cached()).isFalse();
        assertThat(av2.cached()).isTrue();
        assertThat(av1.occupiedRanges()).hasSize(2);
    }

    @Test
    void fiftyConcurrentIdenticalIdempotencyKeys_createExactlyOneRow_andPayloadMismatchReturns409() throws Exception {
        PropertyResponse property = createProperty("IDEM-" + UUID.randomUUID().toString().substring(0, 8));
        String sharedKey = "shared-key-" + UUID.randomUUID();
        CreateHoldRequest req = new CreateHoldRequest(
                property.id(), "Ayni Misafir", "+905552223344", BookingChannel.INSTAGRAM,
                LocalDate.of(2027, 8, 1), LocalDate.of(2027, 8, 3), null);

        int threads = 50;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ResponseEntity<String>>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                HttpHeaders headers = new HttpHeaders();
                headers.set("Idempotency-Key", sharedKey);
                return rest.postForEntity("/api/v1/reservations/holds", new HttpEntity<>(req, headers), String.class);
            }));
        }
        ready.await();
        start.countDown();

        int ok201 = 0;
        int inProgress409 = 0;
        for (Future<ResponseEntity<String>> f : futures) {
            ResponseEntity<String> r = f.get();
            if (r.getStatusCode().value() == 201) {
                ok201++;
            } else if (r.getStatusCode().value() == 409) {
                inProgress409++;
            }
        }
        pool.shutdown();

        assertThat(ok201).isGreaterThanOrEqualTo(1);
        assertThat(ok201 + inProgress409).isEqualTo(threads);

        Integer rowCount = jdbc.sql("SELECT COUNT(*) FROM reservations WHERE property_id = :pid")
                .param("pid", property.id())
                .query(Integer.class)
                .single();
        assertThat(rowCount).isEqualTo(1);

        // Reusing same Idempotency-Key with DIFFERENT payload MUST return 409
        CreateHoldRequest diffReq = new CreateHoldRequest(
                property.id(), "Farkli Misafir", "+905552223344", BookingChannel.INSTAGRAM,
                LocalDate.of(2027, 8, 5), LocalDate.of(2027, 8, 7), null);
        HttpHeaders headers = new HttpHeaders();
        headers.set("Idempotency-Key", sharedKey);
        ResponseEntity<String> mismatch = rest.postForEntity(
                "/api/v1/reservations/holds", new HttpEntity<>(diffReq, headers), String.class);
        assertThat(mismatch.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(mismatch.getBody()).contains("IDEMPOTENCY_KEY_REUSED_WITH_DIFFERENT_PAYLOAD");
    }

    @Test
    void expiredHoldReleasesDateRangeForNewGuest() {
        PropertyResponse property = createProperty("EXP-" + UUID.randomUUID().toString().substring(0, 8));
        HttpHeaders h1 = new HttpHeaders();
        h1.set("Idempotency-Key", "exp-1-" + property.id());
        CreateHoldRequest req = new CreateHoldRequest(
                property.id(), "Geciken Misafir", "+905550001122", BookingChannel.PHONE,
                LocalDate.of(2027, 9, 10), LocalDate.of(2027, 9, 12), null);
        ResponseEntity<ReservationResponse> r1 = rest.postForEntity(
                "/api/v1/reservations/holds", new HttpEntity<>(req, h1), ReservationResponse.class);
        assertThat(r1.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        // Fast-forward hold_expires_at into the past and run sweeper
        jdbc.sql("UPDATE reservations SET hold_expires_at = :past WHERE id = :id")
                .param("past", Timestamp.from(Instant.now().minusSeconds(60)))
                .param("id", r1.getBody().id())
                .update();

        int swept = holdExpirySweeper.sweepOnce(100);
        assertThat(swept).isGreaterThanOrEqualTo(1);

        // Same dates are now bookable again!
        HttpHeaders h2 = new HttpHeaders();
        h2.set("Idempotency-Key", "exp-2-" + property.id());
        ResponseEntity<ReservationResponse> r2 = rest.postForEntity(
                "/api/v1/reservations/holds", new HttpEntity<>(req, h2), ReservationResponse.class);
        assertThat(r2.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }

    private PropertyResponse createProperty(String code) {
        CreatePropertyRequest req = new CreatePropertyRequest(
                code, "Sapanca Villa " + code, "Sapanca", 4, new BigDecimal("9000.00"), new BigDecimal("0.30"));
        ResponseEntity<PropertyResponse> resp = rest.postForEntity("/api/v1/properties", req, PropertyResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }
}
