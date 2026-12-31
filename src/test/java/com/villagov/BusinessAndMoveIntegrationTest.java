package com.villagov;

import static org.assertj.core.api.Assertions.assertThat;

import com.villagov.auth.AuthDtos.AuthResponse;
import com.villagov.auth.AuthDtos.CreateOrAssignOwnerRequest;
import com.villagov.auth.AuthDtos.RegisterOperatorRequest;
import com.villagov.auth.AuthDtos.TenantProfile;
import com.villagov.auth.AuthDtos.UpdateTenantRequest;
import com.villagov.business.BusinessDtos.BusinessResponse;
import com.villagov.business.BusinessDtos.CreateBusinessRequest;
import com.villagov.business.BusinessDtos.UpdateBusinessRequest;
import com.villagov.calendar.CalendarController.CalendarResponse;
import com.villagov.payment.PaymentDtos.PayReservationRequest;
import com.villagov.payment.PaymentDtos.PaymentResponse;
import com.villagov.payment.PaymentMethod;
import com.villagov.property.PropertyDtos.AvailabilityResponse;
import com.villagov.property.PropertyDtos.AvailablePropertiesResponse;
import com.villagov.property.PropertyDtos.CreatePropertyRequest;
import com.villagov.property.PropertyDtos.PropertyResponse;
import com.villagov.property.PropertyDtos.UpdatePropertyRequest;
import com.villagov.publicapi.PublicBookingController.PublicPropertyView;
import com.villagov.publicapi.PublicBookingController.PublicReservationView;
import com.villagov.reservation.BookingChannel;
import com.villagov.reservation.ReservationDtos.CreateHoldRequest;
import com.villagov.reservation.ReservationDtos.MoveOptionsResponse;
import com.villagov.reservation.ReservationDtos.MoveReservationRequest;
import com.villagov.reservation.ReservationDtos.ReservationDetailResponse;
import com.villagov.reservation.ReservationDtos.ReservationResponse;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class BusinessAndMoveIntegrationTest extends AbstractIntegrationTest {

    private static final ZoneId ISTANBUL = ZoneId.of("Europe/Istanbul");

    @Test
    void multiBusiness_isolatesTenants_syncsSingleBusinessOnTenantPatch_andPublicUsesPropertyBusinessIban() {
        AuthResponse opA = registerOperator("Ilk Isletme A", "biza-" + UUID.randomUUID() + "@test.local");
        AuthResponse opB = registerOperator("Ilk Isletme B", "bizb-" + UUID.randomUUID() + "@test.local");
        HttpHeaders authA = bearer(opA.accessToken());
        HttpHeaders authB = bearer(opB.accessToken());

        // Single default business exists after register
        List<BusinessResponse> initialA = listBusinesses(authA);
        assertThat(initialA).hasSize(1);
        UUID bizA1 = initialA.get(0).id();

        // Tenant patch syncs to the single business
        rest.exchange(
                "/api/v1/tenant",
                HttpMethod.PATCH,
                new HttpEntity<>(new UpdateTenantRequest(
                        "Sapanca Bir", "+905551110001", "TR111111111111111111111111", "Sapanca Bir Ltd."), authA),
                TenantProfile.class);
        assertThat(listBusinesses(authA).get(0).ibanInfo()).isEqualTo("TR111111111111111111111111");

        // Creating property without businessId succeeds automatically when tenant has 1 business
        PropertyResponse pA1 = createPropertyAs(authA, "BA-1", "Villa A1", 4, "9000.00", null);
        assertThat(pA1.businessId()).isEqualTo(bizA1);
        assertThat(pA1.businessName()).isEqualTo("Sapanca Bir");

        // Add a second business with its own IBAN/WhatsApp
        BusinessResponse bizA2 = rest.postForEntity(
                "/api/v1/businesses",
                new HttpEntity<>(new CreateBusinessRequest(
                        "Masukiye Iki", "+905552220002", "TR222222222222222222222222", "Masukiye Iki A.S."), authA),
                BusinessResponse.class).getBody();

        // Creating property without businessId when >1 business exists MUST fail with 422 BUSINESS_ID_REQUIRED
        ResponseEntity<String> missingBiz = rest.postForEntity(
                "/api/v1/properties",
                new HttpEntity<>(new CreatePropertyRequest(
                        "BA-MISS", "No Biz", "Sapanca", 4, new BigDecimal("8000.00"), new BigDecimal("0.30")), authA),
                String.class);
        assertThat(missingBiz.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(missingBiz.getBody()).contains("BUSINESS_ID_REQUIRED");

        // Create property under second business
        PropertyResponse pA2 = createPropertyAs(authA, "BA-2", "Villa A2", 6, "12000.00", bizA2.id());
        assertThat(pA2.businessId()).isEqualTo(bizA2.id());

        // Public pages return each property's own business name, WhatsApp, and IBAN
        HttpHeaders anon = new HttpHeaders();
        anon.set("X-Test-Anonymous", "true");
        PublicPropertyView pub1 = rest.exchange(
                "/api/v1/public/properties/{slug}", HttpMethod.GET, new HttpEntity<>(null, anon),
                PublicPropertyView.class, pA1.slug()).getBody();
        PublicPropertyView pub2 = rest.exchange(
                "/api/v1/public/properties/{slug}", HttpMethod.GET, new HttpEntity<>(null, anon),
                PublicPropertyView.class, pA2.slug()).getBody();
        assertThat(pub1.businessName()).isEqualTo("Sapanca Bir");
        assertThat(pub1.businessWhatsappPhone()).isEqualTo("+905551110001");
        assertThat(pub2.businessName()).isEqualTo("Masukiye Iki");
        assertThat(pub2.businessWhatsappPhone()).isEqualTo("+905552220002");

        LocalDate ci = LocalDate.now(ISTANBUL).plusDays(10);
        ReservationResponse r2 = createHoldAs(authA, pA2.id(), "Biz2 Misafir", ci, ci.plusDays(2));
        PublicReservationView pubRes2 = rest.exchange(
                "/api/v1/public/reservations/{token}", HttpMethod.GET, new HttpEntity<>(null, anon),
                PublicReservationView.class, r2.publicToken()).getBody();
        assertThat(pubRes2.ibanInfo()).isEqualTo("TR222222222222222222222222");
        assertThat(pubRes2.accountHolder()).isEqualTo("Masukiye Iki A.S.");

        // Tenant B cannot update Tenant A's business (404)
        ResponseEntity<String> crossPatch = rest.exchange(
                "/api/v1/businesses/{id}",
                HttpMethod.PATCH,
                new HttpEntity<>(new UpdateBusinessRequest("Hacked", null, null, null), authB),
                String.class,
                bizA2.id());
        assertThat(crossPatch.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void calendarAndAvailableFinder_returnExactActiveRangesAndFreeVillas() {
        AuthResponse op = registerOperator("Takvim Isletme", "cal-" + UUID.randomUUID() + "@test.local");
        HttpHeaders auth = bearer(op.accessToken());
        UUID biz1 = listBusinesses(auth).get(0).id();

        PropertyResponse p1 = createPropertyAs(auth, "C-1", "Bungalov 1", 4, "9000.00", biz1);
        PropertyResponse p2 = createPropertyAs(auth, "C-2", "Bungalov 2", 4, "10000.00", biz1);

        LocalDate base = LocalDate.now(ISTANBUL).plusDays(14);
        // p1 occupied base..base+2 and base+4..base+6; p2 occupied base+2..base+4
        ReservationResponse r1a = createHoldAs(auth, p1.id(), "Misafir A", base, base.plusDays(2));
        payAs(auth, r1a.id(), PaymentMethod.IBAN, "5000.00", null);
        createHoldAs(auth, p1.id(), "Misafir B", base.plusDays(4), base.plusDays(6));
        createHoldAs(auth, p2.id(), "Misafir C", base.plusDays(2), base.plusDays(4));

        // Release one expired hold on p2 later -> must NOT appear in calendar or block availability
        ReservationResponse released = createHoldAs(auth, p2.id(), "Iptal Edilen", base, base.plusDays(2));
        rest.exchange(
                "/api/v1/reservations/{id}/release-hold", HttpMethod.POST, new HttpEntity<>(null, auth),
                ReservationResponse.class, released.id());

        // Calendar endpoint
        CalendarResponse cal = rest.exchange(
                "/api/v1/calendar?from={from}&to={to}&businessId={bid}",
                HttpMethod.GET,
                new HttpEntity<>(null, auth),
                CalendarResponse.class,
                base, base.plusDays(10), biz1).getBody();
        assertThat(cal.properties()).hasSize(2);
        assertThat(cal.reservations()).hasSize(3);
        assertThat(cal.reservations())
                .filteredOn(r -> r.id().equals(r1a.id()))
                .first()
                .satisfies(r -> {
                    assertThat(r.paidAmountTry()).isEqualByComparingTo("5000.00");
                    assertThat(r.remainingAmountTry()).isEqualByComparingTo("13000.00");
                });

        // > 62 days rejected with 422
        ResponseEntity<String> tooWide = rest.exchange(
                "/api/v1/calendar?from={from}&to={to}",
                HttpMethod.GET,
                new HttpEntity<>(null, auth),
                String.class,
                base, base.plusDays(70));
        assertThat(tooWide.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);

        // Available finder for base+2..base+4 -> ONLY p1 is free, with businessName and suggested total
        AvailablePropertiesResponse avail = rest.exchange(
                "/api/v1/properties/available?checkIn={in}&checkOut={out}",
                HttpMethod.GET,
                new HttpEntity<>(null, auth),
                AvailablePropertiesResponse.class,
                base.plusDays(2), base.plusDays(4)).getBody();
        assertThat(avail.nights()).isEqualTo(2L);
        assertThat(avail.properties()).hasSize(1);
        assertThat(avail.properties().get(0).id()).isEqualTo(p1.id());
        assertThat(avail.properties().get(0).businessName()).isEqualTo("Takvim Isletme");
        assertThat(avail.properties().get(0).suggestedTotalTry()).isEqualByComparingTo("18000.00");
    }

    @Test
    void moveReservation_handlesHappyPathFlagsUndoGuardsAndConcurrentRace() throws Exception {
        AuthResponse opA = registerOperator("Tasima Ana Isletme", "mva-" + UUID.randomUUID() + "@test.local");
        AuthResponse opB = registerOperator("Baska Tenant", "mvb-" + UUID.randomUUID() + "@test.local");
        HttpHeaders authA = bearer(opA.accessToken());
        HttpHeaders authB = bearer(opB.accessToken());

        UUID biz1 = listBusinesses(authA).get(0).id();
        BusinessResponse biz2 = rest.postForEntity(
                "/api/v1/businesses",
                new HttpEntity<>(new CreateBusinessRequest("Yan Isletme", null, null, null), authA),
                BusinessResponse.class).getBody();

        PropertyResponse p1 = createPropertyAs(authA, "MV-1", "Bungalov 1", 6, "9500.00", biz1);
        PropertyResponse p2 = createPropertyAs(authA, "MV-2", "Bungalov 2", 4, "9500.00", biz1);
        PropertyResponse p3Inactive = createPropertyAs(authA, "MV-3", "Pasif Bungalov", 4, "9500.00", biz1);
        rest.exchange(
                "/api/v1/properties/{id}", HttpMethod.PATCH,
                new HttpEntity<>(new UpdatePropertyRequest(null, null, null, null, null, false), authA),
                PropertyResponse.class, p3Inactive.id());
        PropertyResponse pOtherBiz = createPropertyAs(authA, "MV-B2", "Yan Villa", 6, "12000.00", biz2.id());
        PropertyResponse pForeignTenant = createPropertyAs(authB, "MV-FT", "Yabanci Villa", 6, "10000.00", null);

        // Assign an owner ONLY to p2 so moving p1 -> p2 sets differentOwner = true
        rest.postForEntity(
                "/api/v1/owners",
                new HttpEntity<>(new CreateOrAssignOwnerRequest(
                        "Sahip", "mv-owner-" + UUID.randomUUID() + "@test.local", "Sifre12345!", List.of(p2.id())), authA),
                Object.class);

        LocalDate base = LocalDate.now(ISTANBUL).plusDays(14);
        ReservationResponse rMove = createHoldAs(authA, p1.id(), "Ayse Y.", base.plusDays(2), base.plusDays(4));
        payAs(authA, rMove.id(), PaymentMethod.CASH, "5000.00", null);

        // Move options flags: p2 is lowerCapacity=true and differentOwner=true; inactive/otherBiz excluded
        MoveOptionsResponse opts = rest.exchange(
                "/api/v1/reservations/{id}/move-options", HttpMethod.GET, new HttpEntity<>(null, authA),
                MoveOptionsResponse.class, rMove.id()).getBody();
        assertThat(opts.options()).hasSize(1);
        assertThat(opts.options().get(0).propertyId()).isEqualTo(p2.id());
        assertThat(opts.options().get(0).lowerCapacity()).isTrue();
        assertThat(opts.options().get(0).differentOwner()).isTrue();

        // Warm availability cache for BOTH p1 and p2 before moving
        rest.exchange(
                "/api/v1/properties/{id}/availability?from={f}&to={t}", HttpMethod.GET,
                new HttpEntity<>(null, authA), AvailabilityResponse.class, p1.id(), base, base.plusDays(6));
        rest.exchange(
                "/api/v1/properties/{id}/availability?from={f}&to={t}", HttpMethod.GET,
                new HttpEntity<>(null, authA), AvailabilityResponse.class, p2.id(), base, base.plusDays(6));

        // Guard checks: same property (422), different business (422), inactive (409), foreign tenant (404)
        assertThat(moveRaw(authA, rMove.id(), p1.id(), "mv-same").getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(moveRaw(authA, rMove.id(), pOtherBiz.id(), "mv-biz").getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(moveRaw(authA, rMove.id(), p3Inactive.id(), "mv-inact").getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(moveRaw(authA, rMove.id(), pForeignTenant.id(), "mv-for").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        // Happy move p1 -> p2: dates, total, paid, publicToken, cancelDepositRatio preserved
        ResponseEntity<ReservationResponse> movedResp = move(authA, rMove.id(), p2.id(), "mv-ok-1");
        assertThat(movedResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        ReservationResponse moved = movedResp.getBody();
        assertThat(moved.propertyId()).isEqualTo(p2.id());
        assertThat(moved.checkIn()).isEqualTo(rMove.checkIn());
        assertThat(moved.checkOut()).isEqualTo(rMove.checkOut());
        assertThat(moved.totalAmountTry()).isEqualByComparingTo(rMove.totalAmountTry());
        assertThat(moved.paidAmountTry()).isEqualByComparingTo("5000.00");
        assertThat(moved.publicToken()).isEqualTo(rMove.publicToken());
        assertThat(moved.cancelDepositRatio()).isEqualByComparingTo(rMove.cancelDepositRatio());

        // Both properties' availability caches were evicted (cached=false on next read)
        AvailabilityResponse av1 = rest.exchange(
                "/api/v1/properties/{id}/availability?from={f}&to={t}", HttpMethod.GET,
                new HttpEntity<>(null, authA), AvailabilityResponse.class, p1.id(), base, base.plusDays(6)).getBody();
        AvailabilityResponse av2 = rest.exchange(
                "/api/v1/properties/{id}/availability?from={f}&to={t}", HttpMethod.GET,
                new HttpEntity<>(null, authA), AvailabilityResponse.class, p2.id(), base, base.plusDays(6)).getBody();
        assertThat(av1.cached()).isFalse();
        assertThat(av1.occupiedRanges()).isEmpty();
        assertThat(av2.cached()).isFalse();
        assertThat(av2.occupiedRanges()).hasSize(1);

        // Undo move back p2 -> p1
        assertThat(move(authA, rMove.id(), p1.id(), "mv-undo-1").getBody().propertyId()).isEqualTo(p1.id());

        // Moving into an occupied slot returns 409 and leaves reservation on p1
        createHoldAs(authA, p2.id(), "Blokaj Misafir", base.plusDays(2), base.plusDays(4));
        ResponseEntity<String> conflict = moveRaw(authA, rMove.id(), p2.id(), "mv-conflict");
        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(conflict.getBody()).contains("DATE_RANGE_UNAVAILABLE");
        ReservationDetailResponse unchanged = rest.exchange(
                "/api/v1/reservations/{id}", HttpMethod.GET, new HttpEntity<>(null, authA),
                ReservationDetailResponse.class, rMove.id()).getBody();
        assertThat(unchanged.reservation().propertyId()).isEqualTo(p1.id());

        // Pending/UNKNOWN payment blocks move (409 PAYMENT_IN_FLIGHT)
        payAs(authA, rMove.id(), PaymentMethod.POS, "3000.00", "TIMEOUT_WITH_DEBIT");
        ResponseEntity<String> blockedByPay = moveRaw(authA, rMove.id(), p2.id(), "mv-inflight");
        assertThat(blockedByPay.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(blockedByPay.getBody()).contains("PAYMENT_IN_FLIGHT");

        // Past check-in reservation cannot be moved (409 MOVE_PAST_CHECKIN_NOT_ALLOWED)
        ReservationResponse pastRes = createHoldAs(authA, p1.id(), "Gecmis", base.plusDays(20), base.plusDays(22));
        jdbc.sql("UPDATE reservations SET stay_period = daterange(:inD, :outD, '[)') WHERE id = :id")
                .param("inD", Date.valueOf(LocalDate.now(ISTANBUL).minusDays(2)))
                .param("outD", Date.valueOf(LocalDate.now(ISTANBUL)))
                .param("id", pastRes.id())
                .update();
        ResponseEntity<String> blockedPast = moveRaw(authA, pastRes.id(), p2.id(), "mv-past");
        assertThat(blockedPast.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(blockedPast.getBody()).contains("MOVE_PAST_CHECKIN_NOT_ALLOWED");

        // Two concurrent moves into the EXACT same empty gap -> 1 succeeds (200), 1 fails (409)
        PropertyResponse pGap = createPropertyAs(authA, "MV-GAP", "Bosluk Hedef", 4, "9500.00", biz1);
        LocalDate gapIn = base.plusDays(30);
        ReservationResponse racer1 = createHoldAs(authA, p1.id(), "Yarisci 1", gapIn, gapIn.plusDays(2));
        ReservationResponse racer2 = createHoldAs(authA, p2.id(), "Yarisci 2", gapIn, gapIn.plusDays(2));

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        Future<Integer> f1 = pool.submit(() -> {
            ready.countDown();
            start.await();
            return moveRaw(authA, racer1.id(), pGap.id(), "mv-race-1").getStatusCode().value();
        });
        Future<Integer> f2 = pool.submit(() -> {
            ready.countDown();
            start.await();
            return moveRaw(authA, racer2.id(), pGap.id(), "mv-race-2").getStatusCode().value();
        });
        ready.await();
        start.countDown();
        int c1 = f1.get();
        int c2 = f2.get();
        pool.shutdown();

        assertThat(List.of(c1, c2)).containsExactlyInAnyOrder(200, 409);
    }

    private AuthResponse registerOperator(String businessName, String email) {
        HttpHeaders anon = new HttpHeaders();
        anon.set("X-Test-Anonymous", "true");
        ResponseEntity<AuthResponse> resp = rest.postForEntity(
                "/api/v1/auth/register",
                new HttpEntity<>(new RegisterOperatorRequest(
                        businessName, "Yetkili", email, "GucluSifre2026!", "+905550001122", null, null), anon),
                AuthResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }

    private List<BusinessResponse> listBusinesses(HttpHeaders auth) {
        return rest.exchange(
                "/api/v1/businesses", HttpMethod.GET, new HttpEntity<>(null, auth),
                new ParameterizedTypeReference<List<BusinessResponse>>() {}).getBody();
    }

    @Test
    void deactivatedPropertyWithActiveReservationRemainsVisibleInCalendar() {
        AuthResponse tenant = registerOperator("Pasif Villa Test", "pasif-" + UUID.randomUUID() + "@test.local");
        HttpHeaders auth = bearer(tenant.accessToken());
        BusinessResponse biz = rest.exchange(
                "/api/v1/businesses", HttpMethod.GET, new HttpEntity<>(null, auth),
                new ParameterizedTypeReference<List<BusinessResponse>>() {}).getBody().get(0);

        PropertyResponse withStay = createPropertyAs(auth, "INACT-STAY", "Dolu Pasif Villa", 4, "9000.00", biz.id());
        PropertyResponse emptyInactive = createPropertyAs(auth, "INACT-EMP", "Bos Pasif Villa", 4, "9000.00", biz.id());

        LocalDate base = LocalDate.now(ISTANBUL).plusDays(5);
        ReservationResponse hold = createHoldAs(auth, withStay.id(), "Aktif Misafir", base, base.plusDays(2));

        // Deactivate both properties
        rest.exchange(
                "/api/v1/properties/{id}", HttpMethod.PATCH,
                new HttpEntity<>(new UpdatePropertyRequest(null, null, null, null, null, false, null, null, null), auth),
                PropertyResponse.class, withStay.id());
        rest.exchange(
                "/api/v1/properties/{id}", HttpMethod.PATCH,
                new HttpEntity<>(new UpdatePropertyRequest(null, null, null, null, null, false, null, null, null), auth),
                PropertyResponse.class, emptyInactive.id());

        CalendarResponse cal = rest.exchange(
                "/api/v1/calendar?from={f}&to={t}", HttpMethod.GET,
                new HttpEntity<>(null, auth), CalendarResponse.class, base, base.plusDays(5)).getBody();

        assertThat(cal.properties()).extracting(PropertyResponse::id)
                .contains(withStay.id())
                .doesNotContain(emptyInactive.id());
        assertThat(cal.reservations()).extracting(ReservationResponse::id).contains(hold.id());
    }

    private PropertyResponse createPropertyAs(
            HttpHeaders auth, String code, String name, int maxGuests, String rate, UUID businessId) {
        ResponseEntity<PropertyResponse> resp = rest.postForEntity(
                "/api/v1/properties",
                new HttpEntity<>(new CreatePropertyRequest(
                        code, name, "Sapanca", maxGuests, new BigDecimal(rate),
                        new BigDecimal("0.30"), null, null, businessId), auth),
                PropertyResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }

    private ReservationResponse createHoldAs(
            HttpHeaders auth, UUID propId, String guest, LocalDate in, LocalDate out) {
        HttpHeaders h = new HttpHeaders();
        h.putAll(auth);
        h.set("Idempotency-Key", "bm-h-" + UUID.randomUUID());
        ResponseEntity<ReservationResponse> resp = rest.postForEntity(
                "/api/v1/reservations/holds",
                new HttpEntity<>(new CreateHoldRequest(
                        propId, guest, "+905551112233", BookingChannel.WHATSAPP, in, out, null), h),
                ReservationResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }

    private ResponseEntity<PaymentResponse> payAs(
            HttpHeaders auth, UUID resId, PaymentMethod method, String amount, String mockMode) {
        HttpHeaders h = new HttpHeaders();
        h.putAll(auth);
        h.set("Idempotency-Key", "bm-p-" + UUID.randomUUID());
        if (mockMode != null) {
            h.set("X-Mock-Bank-Mode", mockMode);
        }
        return rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(method, new BigDecimal(amount)), h),
                PaymentResponse.class,
                resId);
    }

    private ResponseEntity<ReservationResponse> move(
            HttpHeaders auth, UUID resId, UUID targetPropId, String key) {
        HttpHeaders h = new HttpHeaders();
        h.putAll(auth);
        h.set("Idempotency-Key", key);
        return rest.postForEntity(
                "/api/v1/reservations/{id}/move",
                new HttpEntity<>(new MoveReservationRequest(targetPropId), h),
                ReservationResponse.class,
                resId);
    }

    private ResponseEntity<String> moveRaw(
            HttpHeaders auth, UUID resId, UUID targetPropId, String key) {
        HttpHeaders h = new HttpHeaders();
        h.putAll(auth);
        h.set("Idempotency-Key", key);
        return rest.postForEntity(
                "/api/v1/reservations/{id}/move",
                new HttpEntity<>(new MoveReservationRequest(targetPropId), h),
                String.class,
                resId);
    }

    private static HttpHeaders bearer(String token) {
        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth(token);
        return h;
    }
}
