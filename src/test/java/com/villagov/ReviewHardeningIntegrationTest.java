package com.villagov;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.villagov.auth.AuthDtos.AuthResponse;
import com.villagov.auth.AuthDtos.ChangePasswordRequest;
import com.villagov.auth.AuthDtos.LoginRequest;
import com.villagov.auth.AuthDtos.RegisterOperatorRequest;
import com.villagov.common.ApiException;
import com.villagov.common.RateLimitInterceptor;
import com.villagov.common.RedisRateLimiter;
import com.villagov.payment.MockBankGateway;
import com.villagov.payment.MockBankMode;
import com.villagov.payment.PaymentAndRefundWorker;
import com.villagov.payment.PaymentIntentRepository;
import com.villagov.payment.PaymentKind;
import com.villagov.payment.PaymentMethod;
import com.villagov.payment.PaymentStatus;
import com.villagov.property.AvailabilityCacheService;
import com.villagov.property.PropertyDtos.AvailabilityResponse;
import com.villagov.property.PropertyDtos.CreatePropertyRequest;
import com.villagov.property.PropertyDtos.PropertyResponse;
import com.villagov.publicapi.PublicBookingController.PublicCreateHoldRequest;
import com.villagov.publicapi.PublicBookingController.PublicReservationView;
import com.villagov.reservation.BookingChannel;
import com.villagov.reservation.HoldExpirySweeper;
import com.villagov.reservation.ReservationDtos.CreateHoldRequest;
import com.villagov.reservation.ReservationDtos.ReservationDetailResponse;
import com.villagov.reservation.ReservationDtos.ReservationResponse;
import com.villagov.reservation.ReservationRepository;
import com.villagov.reservation.ReservationStatus;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class ReviewHardeningIntegrationTest extends AbstractIntegrationTest {

    private static final ZoneId ISTANBUL = ZoneId.of("Europe/Istanbul");

    @Autowired
    private PaymentIntentRepository paymentIntentRepo;

    @Autowired
    private PaymentAndRefundWorker paymentWorker;

    @Autowired
    private HoldExpirySweeper holdExpirySweeper;

    @Autowired
    private ReservationRepository reservationRepo;

    @Autowired
    private AvailabilityCacheService availabilityCache;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Test
    void stalePendingDeposit_recoveredByWorker_bothSucceededAndNotFoundUnlockDates() {
        PropertyResponse prop = createProperty("STP-" + UUID.randomUUID().toString().substring(0, 8));
        LocalDate checkInA = LocalDate.now(ISTANBUL).plusDays(20);
        ReservationResponse holdA = createHold(prop.id(), checkInA, checkInA.plusDays(2));

        // Simulate crash after Tx 1 created PENDING intent and bank actually debited customer
        UUID intentIdA = UUID.randomUUID();
        String txIdA = "VG-CRASH-OK-" + intentIdA;
        Instant staleTime = Instant.now().minusSeconds(120);
        BigDecimal amountA = new BigDecimal("4800.00");
        paymentIntentRepo.insert(
                intentIdA,
                DEFAULT_TEST_TENANT_ID,
                holdA.id(),
                PaymentKind.PAYMENT,
                amountA,
                PaymentMethod.POS,
                txIdA,
                PaymentStatus.PENDING,
                null,
                staleTime);
        mockBankGateway.charge(txIdA, amountA, MockBankMode.SUCCESS);

        int recoveredA = paymentWorker.pollStalePendingPayments(50, 60);
        assertThat(recoveredA).isGreaterThanOrEqualTo(1);

        ReservationDetailResponse detailA = rest.getForObject(
                "/api/v1/reservations/{id}", ReservationDetailResponse.class, holdA.id());
        assertThat(detailA.reservation().status()).isEqualTo(ReservationStatus.CONFIRMED);
        assertThat(detailA.payments().get(0).status()).isEqualTo("SUCCEEDED");

        // Case B: crash before request reached bank -> NOT_FOUND -> FAILED -> sweeper releases dates
        LocalDate checkInB = LocalDate.now(ISTANBUL).plusDays(25);
        ReservationResponse holdB = createHold(prop.id(), checkInB, checkInB.plusDays(2));
        UUID intentIdB = UUID.randomUUID();
        String txIdB = "VG-CRASH-MISS-" + intentIdB;
        paymentIntentRepo.insert(
                intentIdB,
                DEFAULT_TEST_TENANT_ID,
                holdB.id(),
                PaymentKind.PAYMENT,
                new BigDecimal("4800.00"),
                PaymentMethod.IBAN,
                txIdB,
                PaymentStatus.PENDING,
                null,
                staleTime);

        // Make hold_expires_at overdue; while PENDING sweeper must skip it
        jdbc.sql("UPDATE reservations SET hold_expires_at = :past WHERE id = :id")
                .param("past", Timestamp.from(Instant.now().minusSeconds(60)))
                .param("id", holdB.id())
                .update();
        holdExpirySweeper.sweepOnce(100);
        ReservationDetailResponse stillHold = rest.getForObject(
                "/api/v1/reservations/{id}", ReservationDetailResponse.class, holdB.id());
        assertThat(stillHold.reservation().status()).isEqualTo(ReservationStatus.HOLD);

        // Reconcile stale PENDING -> FAILED, then sweeper frees calendar dates
        int recoveredB = paymentWorker.pollStalePendingPayments(50, 60);
        assertThat(recoveredB).isGreaterThanOrEqualTo(1);
        holdExpirySweeper.sweepOnce(100);

        ReservationDetailResponse expired = rest.getForObject(
                "/api/v1/reservations/{id}", ReservationDetailResponse.class, holdB.id());
        assertThat(expired.reservation().status()).isEqualTo(ReservationStatus.EXPIRED);
        assertThat(expired.payments().get(0).status()).isEqualTo("FAILED");
    }

    @Test
    void rateLimitInterceptor_ignoresSpoofedClientId_andHonorsTrustedProxyRightToLeft() {
        RedisRateLimiter limiter = new RedisRateLimiter(redisTemplate, Clock.systemUTC(), true, 10);
        RateLimitInterceptor interceptor = new RateLimitInterceptor(limiter, 10, 2, 10, 2, "10.0.0.10");

        String untrustedIp = "198.51.100." + ((int) (System.nanoTime() % 200) + 1);
        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/v1/auth/login");
            req.setRemoteAddr(untrustedIp);
            req.addHeader("X-Client-Id", "spoof-" + i);
            req.addHeader("X-Forwarded-For", "203.0.113." + (i + 10));
            assertThat(interceptor.preHandle(req, new MockHttpServletResponse(), new Object())).isTrue();
        }
        MockHttpServletRequest blockedReq = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        blockedReq.setRemoteAddr(untrustedIp);
        blockedReq.addHeader("X-Client-Id", "spoof-new-id");
        blockedReq.addHeader("X-Forwarded-For", "203.0.113.99");
        assertThatThrownBy(() -> interceptor.preHandle(blockedReq, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(ApiException.class)
                .extracting("code")
                .isEqualTo("RATE_LIMIT_EXCEEDED");

        // Trusted proxy appends real client IP on the right: client-spoofed leftmost entries MUST be ignored
        String realClient = "203.0.113.55";
        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/v1/auth/login");
            req.setRemoteAddr("10.0.0.10");
            req.addHeader("X-Forwarded-For", "1.2.3." + i + ", " + realClient);
            assertThat(interceptor.preHandle(req, new MockHttpServletResponse(), new Object())).isTrue();
        }
        MockHttpServletRequest spoofLeftBlocked = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        spoofLeftBlocked.setRemoteAddr("10.0.0.10");
        spoofLeftBlocked.addHeader("X-Forwarded-For", "9.9.9.9, " + realClient);
        assertThatThrownBy(() -> interceptor.preHandle(spoofLeftBlocked, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(ApiException.class)
                .extracting("code")
                .isEqualTo("RATE_LIMIT_EXCEEDED");

        // Trusted proxy forwards distinct real client IPs -> separate buckets
        MockHttpServletRequest otherRealClient = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        otherRealClient.setRemoteAddr("10.0.0.10");
        otherRealClient.addHeader("X-Forwarded-For", "1.2.3.4, 203.0.113.202");
        assertThat(interceptor.preHandle(otherRealClient, new MockHttpServletResponse(), new Object())).isTrue();

        // Dedicated hourly cap on public hold POST works independently of per-minute browsing cap
        String holdClient = "203.0.113.240";
        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest holdReq =
                    new MockHttpServletRequest("POST", "/api/v1/public/properties/demo-villa/holds");
            holdReq.setRemoteAddr("10.0.0.10");
            holdReq.addHeader("X-Forwarded-For", "5.5.5." + i + ", " + holdClient);
            assertThat(interceptor.preHandle(holdReq, new MockHttpServletResponse(), new Object())).isTrue();
        }
        MockHttpServletRequest holdBlocked =
                new MockHttpServletRequest("POST", "/api/v1/public/properties/demo-villa/holds");
        holdBlocked.setRemoteAddr("10.0.0.10");
        holdBlocked.addHeader("X-Forwarded-For", "7.7.7.7, " + holdClient);
        assertThatThrownBy(() -> interceptor.preHandle(holdBlocked, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(ApiException.class)
                .extracting("code")
                .isEqualTo("RATE_LIMIT_EXCEEDED");
    }

    @Test
    void rateLimitInterceptor_supportsCidrTrustedProxyRanges() {
        RedisRateLimiter limiter = new RedisRateLimiter(redisTemplate, Clock.systemUTC(), true, 10);
        RateLimitInterceptor interceptor =
                new RateLimitInterceptor(limiter, 10, 2, 10, 2, "172.16.0.0/12,10.0.0.0/8");

        String realClient = "203.0.113.77";
        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/v1/auth/login");
            req.setRemoteAddr("172.18.0.5");
            req.addHeader("X-Forwarded-For", "8.8.8." + i + ", " + realClient);
            assertThat(interceptor.preHandle(req, new MockHttpServletResponse(), new Object())).isTrue();
        }
        MockHttpServletRequest spoofBlocked = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        spoofBlocked.setRemoteAddr("172.18.0.5");
        spoofBlocked.addHeader("X-Forwarded-For", "9.9.9.9, " + realClient);
        assertThatThrownBy(() -> interceptor.preHandle(spoofBlocked, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(ApiException.class)
                .extracting("code")
                .isEqualTo("RATE_LIMIT_EXCEEDED");

        // Untrusted remote IP outside 172.16.0.0/12 cannot spoof X-Forwarded-For
        String untrusted = "198.51.100." + ((int) (System.nanoTime() % 180) + 10);
        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/v1/auth/login");
            req.setRemoteAddr(untrusted);
            req.addHeader("X-Forwarded-For", "192.0.2." + (i + 1));
            assertThat(interceptor.preHandle(req, new MockHttpServletResponse(), new Object())).isTrue();
        }
        MockHttpServletRequest untrustedBlocked = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        untrustedBlocked.setRemoteAddr(untrusted);
        untrustedBlocked.addHeader("X-Forwarded-For", "192.0.2.99");
        assertThatThrownBy(() -> interceptor.preHandle(untrustedBlocked, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(ApiException.class)
                .extracting("code")
                .isEqualTo("RATE_LIMIT_EXCEEDED");
    }

    @Test
    void touchVersionAndExpireOverdueHolds_skipsHoldWithPendingIntent() {
        PropertyResponse prop = createProperty("RACE-" + UUID.randomUUID().toString().substring(0, 8));
        LocalDate checkIn = LocalDate.now(ISTANBUL).plusDays(40);
        ReservationResponse hold = createHold(prop.id(), checkIn, checkIn.plusDays(2));

        Integer versionBefore = jdbc.sql("SELECT version FROM reservations WHERE id = :id")
                .param("id", hold.id())
                .query(Integer.class)
                .single();
        int touched = reservationRepo.touchVersion(DEFAULT_TEST_TENANT_ID, hold.id(), Instant.now());
        assertThat(touched).isEqualTo(1);
        Integer versionAfter = jdbc.sql("SELECT version FROM reservations WHERE id = :id")
                .param("id", hold.id())
                .query(Integer.class)
                .single();
        assertThat(versionAfter).isEqualTo(versionBefore + 1);

        jdbc.sql("UPDATE reservations SET hold_expires_at = :past WHERE id = :id")
                .param("past", Timestamp.from(Instant.now().minusSeconds(60)))
                .param("id", hold.id())
                .update();
        UUID pendingId = UUID.randomUUID();
        paymentIntentRepo.insert(
                pendingId,
                DEFAULT_TEST_TENANT_ID,
                hold.id(),
                PaymentKind.PAYMENT,
                new BigDecimal("4800.00"),
                PaymentMethod.IBAN,
                "VG-RACE-" + pendingId,
                PaymentStatus.PENDING,
                null,
                Instant.now());

        List<ReservationRepository.ExpiredHoldRow> expired =
                reservationRepo.expireOverdueHolds(Instant.now(), 100);
        assertThat(expired).noneMatch(row -> row.id().equals(hold.id()));

        ReservationDetailResponse afterSweep = rest.getForObject(
                "/api/v1/reservations/{id}", ReservationDetailResponse.class, hold.id());
        assertThat(afterSweep.reservation().status()).isEqualTo(ReservationStatus.HOLD);
    }

    @Test
    void publicHoldIdempotentRetry_replays201InsteadOf429_andConcurrentSamePhoneRequestsAllowOnlyOne()
            throws Exception {
        PropertyResponse prop = createProperty("PUBR-" + UUID.randomUUID().toString().substring(0, 8));
        LocalDate today = LocalDate.now(ISTANBUL);

        // 1. Mobile retry with identical Idempotency-Key replays 201 + exact same publicToken (NOT 429)
        String retryPhone = "+90533" + String.format("%07d", (int) (Math.abs(System.nanoTime()) % 9_000_000L));
        String sharedKey = "retry-key-" + UUID.randomUUID();
        PublicCreateHoldRequest retryReq = new PublicCreateHoldRequest(
                "Retry Misafir", retryPhone, today.plusDays(10), today.plusDays(12), "Mobil deneme");

        HttpHeaders h1 = new HttpHeaders();
        h1.set("X-Test-Anonymous", "true");
        h1.set("Idempotency-Key", sharedKey);
        ResponseEntity<PublicReservationView> first = rest.postForEntity(
                "/api/v1/public/properties/{slug}/holds",
                new HttpEntity<>(retryReq, h1),
                PublicReservationView.class,
                prop.slug());
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        ResponseEntity<PublicReservationView> replay = rest.postForEntity(
                "/api/v1/public/properties/{slug}/holds",
                new HttpEntity<>(retryReq, h1),
                PublicReservationView.class,
                prop.slug());
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(replay.getBody().publicToken()).isEqualTo(first.getBody().publicToken());

        // 2. 10 concurrent non-overlapping holds with DIFFERENT Idempotency-Keys and SAME phone -> 1x 201, 9x 429
        PropertyResponse prop2 = createProperty("PUBC-" + UUID.randomUUID().toString().substring(0, 8));
        String racePhone = "+90535" + String.format("%07d", (int) (Math.abs(System.nanoTime() + 7) % 9_000_000L));
        int threads = 10;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            final int idx = i;
            results.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                HttpHeaders rh = new HttpHeaders();
                rh.set("X-Test-Anonymous", "true");
                rh.set("Idempotency-Key", "phone-race-" + UUID.randomUUID());
                LocalDate in = today.plusDays(15 + idx * 3L);
                ResponseEntity<String> r = rest.postForEntity(
                        "/api/v1/public/properties/{slug}/holds",
                        new HttpEntity<>(new PublicCreateHoldRequest(
                                "Race " + idx, racePhone, in, in.plusDays(2), null), rh),
                        String.class,
                        prop2.slug());
                return r.getStatusCode().value();
            }));
        }
        ready.await();
        start.countDown();

        int created = 0;
        int rateLimited = 0;
        for (Future<Integer> f : results) {
            int code = f.get();
            if (code == 201) {
                created++;
            } else if (code == 429) {
                rateLimited++;
            }
        }
        pool.shutdown();

        assertThat(created).isEqualTo(1);
        assertThat(rateLimited).isEqualTo(threads - 1);
    }

    @Test
    void publicHoldGuardrails_enforceMaxNightsMaxAdvanceAndNormalizedPhoneLimits() {
        PropertyResponse prop = createProperty("PUBG-" + UUID.randomUUID().toString().substring(0, 8));
        LocalDate today = LocalDate.now(ISTANBUL);

        HttpHeaders anon = new HttpHeaders();
        anon.set("X-Test-Anonymous", "true");
        anon.set("Idempotency-Key", "pg-long-" + UUID.randomUUID());

        // > 14 nights blocked
        ResponseEntity<String> tooLong = rest.postForEntity(
                "/api/v1/public/properties/{slug}/holds",
                new HttpEntity<>(new PublicCreateHoldRequest(
                        "Misafir Uzun", "+905551112233", today.plusDays(10), today.plusDays(25), null), anon),
                String.class,
                prop.slug());
        assertThat(tooLong.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(tooLong.getBody()).contains("PUBLIC_STAY_TOO_LONG");

        // > 365 days in advance blocked
        HttpHeaders hFar = new HttpHeaders();
        hFar.set("X-Test-Anonymous", "true");
        hFar.set("Idempotency-Key", "pg-far-" + UUID.randomUUID());
        ResponseEntity<String> tooFar = rest.postForEntity(
                "/api/v1/public/properties/{slug}/holds",
                new HttpEntity<>(new PublicCreateHoldRequest(
                        "Misafir Uzak", "+905551112233", today.plusDays(400), today.plusDays(402), null), hFar),
                String.class,
                prop.slug());
        assertThat(tooFar.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(tooFar.getBody()).contains("CHECKIN_TOO_FAR_IN_FUTURE");

        // First valid hold with "+90 555 111 22 33" succeeds
        String phoneSuffix = String.format("%07d", (int) (Math.abs(System.nanoTime()) % 9_000_000L));
        HttpHeaders hOk = new HttpHeaders();
        hOk.set("X-Test-Anonymous", "true");
        hOk.set("Idempotency-Key", "pg-ok-" + UUID.randomUUID());
        ResponseEntity<PublicReservationView> ok = rest.postForEntity(
                "/api/v1/public/properties/{slug}/holds",
                new HttpEntity<>(new PublicCreateHoldRequest(
                        "Misafir Ilk", "+90 532 " + phoneSuffix, today.plusDays(10), today.plusDays(12), null), hOk),
                PublicReservationView.class,
                prop.slug());
        assertThat(ok.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        // Second hold with equivalent "0532..." normalized number on same property blocked (429)
        HttpHeaders hDup = new HttpHeaders();
        hDup.set("X-Test-Anonymous", "true");
        hDup.set("Idempotency-Key", "pg-dup-" + UUID.randomUUID());
        ResponseEntity<String> dupPhone = rest.postForEntity(
                "/api/v1/public/properties/{slug}/holds",
                new HttpEntity<>(new PublicCreateHoldRequest(
                        "Misafir Tekrar", "0532" + phoneSuffix, today.plusDays(14), today.plusDays(16), null), hDup),
                String.class,
                prop.slug());
        assertThat(dupPhone.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(dupPhone.getBody()).contains("ACTIVE_HOLD_LIMIT_REACHED");
    }

    @Test
    void availabilityCache_pinnedVersion_preventsStaleWriteIntoNewVersion() {
        UUID propId = UUID.randomUUID();
        LocalDate from = LocalDate.now(ISTANBUL).plusDays(5);
        LocalDate to = from.plusDays(7);

        String versionBeforeRead = availabilityCache.currentVersion(propId);
        // Concurrent write commits and bumps version
        availabilityCache.evictProperty(propId);
        String versionAfterWrite = availabilityCache.currentVersion(propId);
        assertThat(versionAfterWrite).isNotEqualTo(versionBeforeRead);

        // Delayed reader finishes and writes under its captured version
        availabilityCache.put(
                versionBeforeRead, new AvailabilityResponse(propId, from, to, false, List.of(), List.of(from)));

        // Readers on the new version must NOT see the stale response
        assertThat(availabilityCache.get(propId, versionAfterWrite, from, to)).isEmpty();
    }

    @Test
    void passwordChange_immediatelyRevokesOldJwt_whileNewLoginWorks() {
        String email = "revoke-" + UUID.randomUUID() + "@test.local";
        HttpHeaders anon = new HttpHeaders();
        anon.set("X-Test-Anonymous", "true");
        AuthResponse reg = rest.postForEntity(
                "/api/v1/auth/register",
                new HttpEntity<>(new RegisterOperatorRequest(
                        "Revoke Test Isletme", "Test Kullanici", email, "IlkSifre2026!", null, null, null), anon),
                AuthResponse.class).getBody();
        HttpHeaders oldAuth = new HttpHeaders();
        oldAuth.setBearerAuth(reg.accessToken());

        // Old token works before password change
        ResponseEntity<String> before = rest.exchange(
                "/api/v1/auth/me", HttpMethod.GET, new HttpEntity<>(null, oldAuth), String.class);
        assertThat(before.getStatusCode()).isEqualTo(HttpStatus.OK);

        // Change password
        ResponseEntity<String> changed = rest.postForEntity(
                "/api/v1/auth/change-password",
                new HttpEntity<>(new ChangePasswordRequest("IlkSifre2026!", "YeniSifre2026!"), oldAuth),
                String.class);
        assertThat(changed.getStatusCode()).isEqualTo(HttpStatus.OK);

        // Old JWT is revoked immediately (401 TOKEN_REVOKED)
        ResponseEntity<String> afterRevoke = rest.exchange(
                "/api/v1/auth/me", HttpMethod.GET, new HttpEntity<>(null, oldAuth), String.class);
        assertThat(afterRevoke.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(afterRevoke.getBody()).contains("TOKEN_REVOKED");

        // Fresh login issues a valid token with incremented token_version
        AuthResponse reLogin = rest.postForEntity(
                "/api/v1/auth/login",
                new HttpEntity<>(new LoginRequest(email, "YeniSifre2026!"), anon),
                AuthResponse.class).getBody();
        HttpHeaders newAuth = new HttpHeaders();
        newAuth.setBearerAuth(reLogin.accessToken());
        ResponseEntity<String> freshMe = rest.exchange(
                "/api/v1/auth/me", HttpMethod.GET, new HttpEntity<>(null, newAuth), String.class);
        assertThat(freshMe.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private PropertyResponse createProperty(String code) {
        CreatePropertyRequest req = new CreatePropertyRequest(
                code, "Villa " + code, "Sapanca", 4, new BigDecimal("8000.00"), new BigDecimal("0.30"));
        ResponseEntity<PropertyResponse> resp = rest.postForEntity("/api/v1/properties", req, PropertyResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }

    private ReservationResponse createHold(UUID propId, LocalDate in, LocalDate out) {
        HttpHeaders h = new HttpHeaders();
        h.set("Idempotency-Key", "rh-hold-" + UUID.randomUUID());
        CreateHoldRequest req = new CreateHoldRequest(
                propId, "Test Misafir", "+905559990011", BookingChannel.WEB, in, out, null);
        ResponseEntity<ReservationResponse> resp = rest.postForEntity(
                "/api/v1/reservations/holds", new HttpEntity<>(req, h), ReservationResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }
}
