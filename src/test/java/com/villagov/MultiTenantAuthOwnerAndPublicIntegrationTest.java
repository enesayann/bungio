package com.villagov;

import static org.assertj.core.api.Assertions.assertThat;

import com.villagov.auth.AuthDtos.AuthResponse;
import com.villagov.auth.AuthDtos.ChangePasswordRequest;
import com.villagov.auth.AuthDtos.CreateOrAssignOwnerRequest;
import com.villagov.auth.AuthDtos.LoginRequest;
import com.villagov.auth.AuthDtos.OwnerSummary;
import com.villagov.auth.AuthDtos.RegisterOperatorRequest;
import com.villagov.auth.AuthDtos.TenantProfile;
import com.villagov.auth.AuthDtos.UpdateTenantRequest;
import com.villagov.dashboard.DashboardController.TodayDashboardResponse;
import com.villagov.ledger.LedgerDtos.TrialBalanceResponse;
import com.villagov.payment.PaymentDtos.PayReservationRequest;
import com.villagov.payment.PaymentDtos.PaymentResponse;
import com.villagov.payment.PaymentKind;
import com.villagov.payment.PaymentMethod;
import com.villagov.property.PropertyDtos.CreatePropertyRequest;
import com.villagov.property.PropertyDtos.PropertyResponse;
import com.villagov.publicapi.PublicBookingController.PublicCreateHoldRequest;
import com.villagov.publicapi.PublicBookingController.PublicPropertyView;
import com.villagov.publicapi.PublicBookingController.PublicReservationView;
import com.villagov.reservation.BookingChannel;
import com.villagov.reservation.ReservationDtos.CreateHoldRequest;
import com.villagov.reservation.ReservationDtos.ReservationResponse;
import com.villagov.reservation.ReservationDtos.UpdateReservationNotesRequest;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class MultiTenantAuthOwnerAndPublicIntegrationTest extends AbstractIntegrationTest {

    private static final ZoneId ISTANBUL = ZoneId.of("Europe/Istanbul");

    @Test
    void unauthenticatedRequests_return401ProblemDetail_whileRegisterAndLoginSucceed() {
        HttpHeaders anon = new HttpHeaders();
        anon.set("X-Test-Anonymous", "true");

        ResponseEntity<String> blockedProps = rest.exchange(
                "/api/v1/properties", HttpMethod.GET, new HttpEntity<>(null, anon), String.class);
        assertThat(blockedProps.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(blockedProps.getBody()).contains("AUTHENTICATION_REQUIRED");

        ResponseEntity<String> blockedOwner = rest.exchange(
                "/api/v1/owner/overview", HttpMethod.GET, new HttpEntity<>(null, anon), String.class);
        assertThat(blockedOwner.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        HttpHeaders badToken = new HttpHeaders();
        badToken.setBearerAuth("eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJiYWQifQ.tampered");
        ResponseEntity<String> tampered = rest.exchange(
                "/api/v1/ledger/trial-balance", HttpMethod.GET, new HttpEntity<>(null, badToken), String.class);
        assertThat(tampered.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(tampered.getBody()).contains("INVALID_TOKEN");
    }

    @Test
    void strictMultiTenantIsolation_separatesPropertiesReservationsNotesPaymentsLedgerAndDashboard() {
        AuthResponse tenantA = registerOperator("Kuzen Bungalov", "kuzen-" + UUID.randomUUID() + "@test.local");
        AuthResponse tenantB = registerOperator("Bizim Villa", "bizim-" + UUID.randomUUID() + "@test.local");

        // Both operators can create a property with the exact same code "GOL-1"
        PropertyResponse propA = createPropertyAs(tenantA.accessToken(), "GOL-1", "Kuzen Gol Evi");
        PropertyResponse propB = createPropertyAs(tenantB.accessToken(), "GOL-1", "Bizim Gol Evi");
        assertThat(propA.id()).isNotEqualTo(propB.id());
        assertThat(propA.slug()).isNotEqualTo(propB.slug());

        // Tenant A updates IBAN/WhatsApp settings, creates a hold with notes, updates notes, and collects deposit
        HttpHeaders authA = bearer(tenantA.accessToken());
        TenantProfile updatedTenantA = rest.exchange(
                "/api/v1/tenant",
                HttpMethod.PATCH,
                new HttpEntity<>(new UpdateTenantRequest(null, "+905559991122", "TR110000111122223333444455", "Kuzen Ltd."), authA),
                TenantProfile.class).getBody();
        assertThat(updatedTenantA.ibanInfo()).isEqualTo("TR110000111122223333444455");

        LocalDate today = LocalDate.now(ISTANBUL);
        HttpHeaders holdHeadersA = bearer(tenantA.accessToken());
        holdHeadersA.set("Idempotency-Key", "ta-hold-" + UUID.randomUUID());
        ReservationResponse resA = rest.postForEntity(
                "/api/v1/reservations/holds",
                new HttpEntity<>(new CreateHoldRequest(
                        propA.id(), "Ahmet Yilmaz", "+905321112233", BookingChannel.WHATSAPP,
                        today, today.plusDays(2), null, "Bebek yatagi istendi"), holdHeadersA),
                ReservationResponse.class).getBody();
        assertThat(resA.notes()).isEqualTo("Bebek yatagi istendi");

        ReservationResponse notesUpdated = rest.exchange(
                "/api/v1/reservations/{id}/notes",
                HttpMethod.PATCH,
                new HttpEntity<>(new UpdateReservationNotesRequest("Bebek yatagi + gec giris 17:00"), authA),
                ReservationResponse.class,
                resA.id()).getBody();
        assertThat(notesUpdated.notes()).isEqualTo("Bebek yatagi + gec giris 17:00");

        HttpHeaders payHeadersA = bearer(tenantA.accessToken());
        payHeadersA.set("Idempotency-Key", "ta-pay-" + UUID.randomUUID());
        rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(PaymentKind.PAYMENT, PaymentMethod.IBAN, new BigDecimal("6000.00")), payHeadersA),
                PaymentResponse.class,
                resA.id());

        // Tenant A sees 6,000.00 TL in trial balance and 1 check-in today on dashboard
        TrialBalanceResponse tbA = rest.exchange(
                "/api/v1/ledger/trial-balance", HttpMethod.GET, new HttpEntity<>(null, authA), TrialBalanceResponse.class).getBody();
        assertThat(tbA.totalDebitsTry()).isEqualByComparingTo("6000.00");

        TodayDashboardResponse dashA = rest.exchange(
                "/api/v1/dashboard/today", HttpMethod.GET, new HttpEntity<>(null, authA), TodayDashboardResponse.class).getBody();
        assertThat(dashA.todayCheckInCount()).isEqualTo(1);
        assertThat(dashA.monthBankCollectedTry()).isEqualByComparingTo("6000.00");

        // Tenant B sees ONLY propB, 0 reservations, 0.00 TL ledger balance, and gets 404 on Tenant A's IDs!
        HttpHeaders authB = bearer(tenantB.accessToken());
        List<PropertyResponse> listB = rest.exchange(
                "/api/v1/properties",
                HttpMethod.GET,
                new HttpEntity<>(null, authB),
                new ParameterizedTypeReference<List<PropertyResponse>>() {}).getBody();
        assertThat(listB).extracting(PropertyResponse::id).containsExactly(propB.id());

        List<ReservationResponse> resListB = rest.exchange(
                "/api/v1/reservations",
                HttpMethod.GET,
                new HttpEntity<>(null, authB),
                new ParameterizedTypeReference<List<ReservationResponse>>() {}).getBody();
        assertThat(resListB).isEmpty();

        TrialBalanceResponse tbB = rest.exchange(
                "/api/v1/ledger/trial-balance", HttpMethod.GET, new HttpEntity<>(null, authB), TrialBalanceResponse.class).getBody();
        assertThat(tbB.totalDebitsTry()).isEqualByComparingTo("0.00");

        ResponseEntity<String> crossRead = rest.exchange(
                "/api/v1/reservations/{id}", HttpMethod.GET, new HttpEntity<>(null, authB), String.class, resA.id());
        assertThat(crossRead.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        HttpHeaders crossPay = bearer(tenantB.accessToken());
        crossPay.set("Idempotency-Key", "cross-pay-" + UUID.randomUUID());
        ResponseEntity<String> crossPayResp = rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(PaymentKind.PAYMENT, PaymentMethod.CASH, new BigDecimal("14000.00")), crossPay),
                String.class,
                resA.id());
        assertThat(crossPayResp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void ownerRole_isReadOnly_masksPhones_proratesCrossMonthAgencyRevenue_andSupportsPasswordChangeAndRevoke() {
        AuthResponse operator = registerOperator("Sapanca Elit", "op-" + UUID.randomUUID() + "@test.local");
        PropertyResponse villa1 = createPropertyAs(operator.accessToken(), "V-1", "Mulk Sahibi Villasi");
        PropertyResponse villa2 = createPropertyAs(operator.accessToken(), "V-2", "Baska Villa");

        String ownerEmail = "owner-" + UUID.randomUUID() + "@test.local";
        HttpHeaders opAuth = bearer(operator.accessToken());
        ResponseEntity<OwnerSummary> createdOwner = rest.postForEntity(
                "/api/v1/owners",
                new HttpEntity<>(new CreateOrAssignOwnerRequest(
                        "Ayan Ailesi", ownerEmail, "GeciciSifre123!", List.of(villa1.id())), opAuth),
                OwnerSummary.class);
        assertThat(createdOwner.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID ownerId = createdOwner.getBody().ownerId();

        // Book a 4-night cross-month AGENCY stay on V-1: 2028-07-30 -> 2028-08-03 (2 nights in Jul, 2 nights in Aug)
        // Rate = 10,000/night -> Total = 40,000 TL; 10% agency commission -> Net = 36,000 TL
        HttpHeaders holdH = bearer(operator.accessToken());
        holdH.set("Idempotency-Key", "own-hold-1-" + UUID.randomUUID());
        ReservationResponse crossStay = rest.postForEntity(
                "/api/v1/reservations/holds",
                new HttpEntity<>(new CreateHoldRequest(
                        villa1.id(), "Gizli Telefon Misafir", "+905339876543", BookingChannel.AGENCY,
                        LocalDate.of(2028, 7, 30), LocalDate.of(2028, 8, 3), new BigDecimal("0.10"), null), holdH),
                ReservationResponse.class).getBody();

        HttpHeaders payH = bearer(operator.accessToken());
        payH.set("Idempotency-Key", "own-pay-1-" + UUID.randomUUID());
        rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(PaymentKind.PAYMENT, PaymentMethod.IBAN, new BigDecimal("6000.00")), payH),
                PaymentResponse.class,
                crossStay.id());

        // Also create an unpaid HOLD in July 2028 -> must NOT count toward occupiedNights or confirmedRevenue!
        HttpHeaders holdH2 = bearer(operator.accessToken());
        holdH2.set("Idempotency-Key", "own-hold-2-" + UUID.randomUUID());
        rest.postForEntity(
                "/api/v1/reservations/holds",
                new HttpEntity<>(new CreateHoldRequest(
                        villa1.id(), "Bekleyen Hold", "+905330001122", BookingChannel.WEB,
                        LocalDate.of(2028, 7, 10), LocalDate.of(2028, 7, 12), null, null), holdH2),
                ReservationResponse.class);

        // Login as OWNER
        HttpHeaders anon = new HttpHeaders();
        anon.set("X-Test-Anonymous", "true");
        AuthResponse ownerLogin = rest.postForEntity(
                "/api/v1/auth/login",
                new HttpEntity<>(new LoginRequest(ownerEmail, "GeciciSifre123!"), anon),
                AuthResponse.class).getBody();
        HttpHeaders ownerAuth = bearer(ownerLogin.accessToken());

        // Owner cannot access operator routes (403) or unassigned villa2 (403)
        ResponseEntity<String> forbiddenOperatorRoute = rest.exchange(
                "/api/v1/ledger/trial-balance", HttpMethod.GET, new HttpEntity<>(null, ownerAuth), String.class);
        assertThat(forbiddenOperatorRoute.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        ResponseEntity<String> forbiddenOtherVilla = rest.exchange(
                "/api/v1/owner/overview?month=2028-07&propertyId={pid}",
                HttpMethod.GET,
                new HttpEntity<>(null, ownerAuth),
                String.class,
                villa2.id());
        assertThat(forbiddenOtherVilla.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // Owner queries July 2028 overview on assigned villa1
        ResponseEntity<Map<String, Object>> julResp = rest.exchange(
                "/api/v1/owner/overview?month=2028-07&propertyId={pid}",
                HttpMethod.GET,
                new HttpEntity<>(null, ownerAuth),
                new ParameterizedTypeReference<Map<String, Object>>() {},
                villa1.id());
        assertThat(julResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> jul = julResp.getBody();
        assertThat(((Number) jul.get("occupiedNights")).intValue()).isEqualTo(2);
        assertThat(new BigDecimal(jul.get("confirmedGrossRevenueTry").toString()))
                .isEqualByComparingTo("20000.00");
        assertThat(new BigDecimal(jul.get("confirmedNetRevenueTry").toString()))
                .isEqualByComparingTo("18000.00");
        String julJson = jul.toString();
        assertThat(julJson).doesNotContain("+905339876543").contains("*****");

        // Owner changes temporary password
        ResponseEntity<String> pwChanged = rest.postForEntity(
                "/api/v1/auth/change-password",
                new HttpEntity<>(new ChangePasswordRequest("GeciciSifre123!", "YeniGucluSifre456!"), ownerAuth),
                String.class);
        assertThat(pwChanged.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<String> oldPwLogin = rest.postForEntity(
                "/api/v1/auth/login",
                new HttpEntity<>(new LoginRequest(ownerEmail, "GeciciSifre123!"), anon),
                String.class);
        assertThat(oldPwLogin.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // Old owner JWT is revoked immediately after password change
        ResponseEntity<String> staleTokenResp = rest.exchange(
                "/api/v1/owner/overview?month=2028-07&propertyId={pid}",
                HttpMethod.GET,
                new HttpEntity<>(null, ownerAuth),
                String.class,
                villa1.id());
        assertThat(staleTokenResp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(staleTokenResp.getBody()).contains("TOKEN_REVOKED");

        // Re-authenticate with the new password
        AuthResponse ownerNewLogin = rest.postForEntity(
                "/api/v1/auth/login",
                new HttpEntity<>(new LoginRequest(ownerEmail, "YeniGucluSifre456!"), anon),
                AuthResponse.class).getBody();
        HttpHeaders ownerNewAuth = bearer(ownerNewLogin.accessToken());

        // Operator revokes owner's access to villa1 -> owner immediately gets 403 for villa1
        ResponseEntity<Void> revoked = rest.exchange(
                "/api/v1/owners/{oid}/properties/{pid}",
                HttpMethod.DELETE,
                new HttpEntity<>(null, opAuth),
                Void.class,
                ownerId,
                villa1.id());
        assertThat(revoked.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        ResponseEntity<String> afterRevoke = rest.exchange(
                "/api/v1/owner/overview?month=2028-07&propertyId={pid}",
                HttpMethod.GET,
                new HttpEntity<>(null, ownerNewAuth),
                String.class,
                villa1.id());
        assertThat(afterRevoke.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void publicGuestShareLinks_allowAnonymousAvailabilityHoldAndStatusTracking_withGistProtection() {
        AuthResponse operator = registerOperator("Gol Kiyisi Bungalov", "pub-" + UUID.randomUUID() + "@test.local");
        HttpHeaders opAuth = bearer(operator.accessToken());
        rest.exchange(
                "/api/v1/tenant",
                HttpMethod.PATCH,
                new HttpEntity<>(new UpdateTenantRequest(
                        null, "+905557778899", "TR550006200000000055556666", "Gol Kiyisi Turizm"), opAuth),
                TenantProfile.class);
        PropertyResponse villa = createPropertyAs(operator.accessToken(), "PUB-1", "Sapanca Camlik Bungalov");

        HttpHeaders anon = new HttpHeaders();
        anon.set("X-Test-Anonymous", "true");

        // 1. Anonymous guest views public villa page by slug
        ResponseEntity<PublicPropertyView> pubProp = rest.exchange(
                "/api/v1/public/properties/{slug}",
                HttpMethod.GET,
                new HttpEntity<>(null, anon),
                PublicPropertyView.class,
                villa.slug());
        assertThat(pubProp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(pubProp.getBody().businessWhatsappPhone()).isEqualTo("+905557778899");

        // 2. Anonymous guest creates a 15-minute HOLD via public endpoint
        LocalDate checkIn = LocalDate.now(ISTANBUL).plusDays(18);
        HttpHeaders pubHoldH = new HttpHeaders();
        pubHoldH.set("X-Test-Anonymous", "true");
        pubHoldH.set("Idempotency-Key", "pub-hold-1-" + UUID.randomUUID());
        ResponseEntity<PublicReservationView> pubHold = rest.postForEntity(
                "/api/v1/public/properties/{slug}/holds",
                new HttpEntity<>(new PublicCreateHoldRequest(
                        "Zeynep Kaya", "+905441112233", checkIn, checkIn.plusDays(2), "Balayi cifti"), pubHoldH),
                PublicReservationView.class,
                villa.slug());
        assertThat(pubHold.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String publicToken = pubHold.getBody().publicToken();
        assertThat(publicToken).hasSize(48);
        assertThat(pubHold.getBody().ibanInfo()).isEqualTo("TR550006200000000055556666");
        assertThat(pubHold.getBody().paidAmountTry()).isEqualByComparingTo("0.00");

        // 3. Second anonymous guest attempting overlapping dates gets 409 DATE_RANGE_UNAVAILABLE
        HttpHeaders pubHoldH2 = new HttpHeaders();
        pubHoldH2.set("X-Test-Anonymous", "true");
        pubHoldH2.set("Idempotency-Key", "pub-hold-2-" + UUID.randomUUID());
        ResponseEntity<String> conflict = rest.postForEntity(
                "/api/v1/public/properties/{slug}/holds",
                new HttpEntity<>(new PublicCreateHoldRequest(
                        "Baska Misafir", "+905449998877", checkIn, checkIn.plusDays(2), null), pubHoldH2),
                String.class,
                villa.slug());
        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(conflict.getBody()).contains("DATE_RANGE_UNAVAILABLE");

        // 4. Operator settles deposit -> guest refreshing /api/v1/public/reservations/{publicToken} sees CONFIRMED
        List<ReservationResponse> opReservations = rest.exchange(
                "/api/v1/reservations",
                HttpMethod.GET,
                new HttpEntity<>(null, opAuth),
                new ParameterizedTypeReference<List<ReservationResponse>>() {}).getBody();
        UUID internalResId = opReservations.get(0).id();

        HttpHeaders opPay = bearer(operator.accessToken());
        opPay.set("Idempotency-Key", "op-pub-pay-" + UUID.randomUUID());
        rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(PaymentKind.PAYMENT, PaymentMethod.IBAN, new BigDecimal("6000.00")), opPay),
                PaymentResponse.class,
                internalResId);

        ResponseEntity<PublicReservationView> refreshed = rest.exchange(
                "/api/v1/public/reservations/{token}",
                HttpMethod.GET,
                new HttpEntity<>(null, anon),
                PublicReservationView.class,
                publicToken);
        assertThat(refreshed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(refreshed.getBody().status()).isEqualTo("CONFIRMED");
        assertThat(refreshed.getBody().paidAmountTry()).isEqualByComparingTo("6000.00");
        assertThat(refreshed.getBody().remainingAmountTry()).isEqualByComparingTo("14000.00");
    }

    @Test
    void operatorCanLoginWithFormattedTurkishPhoneNumber_andWrongPasswordReturns401() {
        HttpHeaders anon = new HttpHeaders();
        anon.set("X-Test-Anonymous", "true");
        String uniqueEmail = "phone-" + UUID.randomUUID() + "@test.local";
        String uniqueLast4 = String.format("%04d", Math.abs(uniqueEmail.hashCode()) % 10000);
        String phone = "+90555999" + uniqueLast4;

        ResponseEntity<AuthResponse> regResp = rest.postForEntity(
                "/api/v1/auth/register",
                new HttpEntity<>(new RegisterOperatorRequest(
                        "Telefon Giris Villa", "Test Isletmeci", uniqueEmail, "GucluSifre2026!", phone, null, null), anon),
                AuthResponse.class);
        assertThat(regResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        // Login with formatted Turkish phone (leading 0 + spaces)
        String formattedPhone = "0555 999 " + uniqueLast4.substring(0, 2) + " " + uniqueLast4.substring(2);
        ResponseEntity<AuthResponse> phoneLogin = rest.postForEntity(
                "/api/v1/auth/login",
                new HttpEntity<>(new LoginRequest(formattedPhone, "GucluSifre2026!"), anon),
                AuthResponse.class);
        assertThat(phoneLogin.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(phoneLogin.getBody().user().email()).isEqualTo(uniqueEmail);

        // Wrong password with phone returns 401
        ResponseEntity<String> wrongPwd = rest.postForEntity(
                "/api/v1/auth/login",
                new HttpEntity<>(new LoginRequest(formattedPhone, "YanlisSifre!"), anon),
                String.class);
        assertThat(wrongPwd.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(wrongPwd.getBody()).contains("INVALID_CREDENTIALS");

        // Second operator shares the same phone with a different password -> both can sign in cleanly
        String email2 = "phone2-" + UUID.randomUUID() + "@test.local";
        rest.postForEntity(
                "/api/v1/auth/register",
                new HttpEntity<>(new RegisterOperatorRequest(
                        "Telefon Giris Villa 2", "Test Isletmeci 2", email2, "BaskaSifre2026!", phone, null, null), anon),
                AuthResponse.class);
        ResponseEntity<AuthResponse> login1 = rest.postForEntity(
                "/api/v1/auth/login",
                new HttpEntity<>(new LoginRequest(formattedPhone, "GucluSifre2026!"), anon),
                AuthResponse.class);
        ResponseEntity<AuthResponse> login2 = rest.postForEntity(
                "/api/v1/auth/login",
                new HttpEntity<>(new LoginRequest(formattedPhone, "BaskaSifre2026!"), anon),
                AuthResponse.class);
        assertThat(login1.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(login1.getBody().user().email()).isEqualTo(uniqueEmail);
        assertThat(login2.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(login2.getBody().user().email()).isEqualTo(email2);

        // Third operator shares phone AND password with first -> 409 AMBIGUOUS_PHONE_LOGIN
        String email3 = "phone3-" + UUID.randomUUID() + "@test.local";
        rest.postForEntity(
                "/api/v1/auth/register",
                new HttpEntity<>(new RegisterOperatorRequest(
                        "Telefon Giris Villa 3", "Test Isletmeci 3", email3, "GucluSifre2026!", phone, null, null), anon),
                AuthResponse.class);
        ResponseEntity<String> ambiguous = rest.postForEntity(
                "/api/v1/auth/login",
                new HttpEntity<>(new LoginRequest(formattedPhone, "GucluSifre2026!"), anon),
                String.class);
        assertThat(ambiguous.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(ambiguous.getBody()).contains("AMBIGUOUS_PHONE_LOGIN");
    }

    private AuthResponse registerOperator(String businessName, String email) {
        HttpHeaders anon = new HttpHeaders();
        anon.set("X-Test-Anonymous", "true");
        ResponseEntity<AuthResponse> resp = rest.postForEntity(
                "/api/v1/auth/register",
                new HttpEntity<>(new RegisterOperatorRequest(
                        businessName, "Yetkili Kisi", email, "GucluSifre2026!", "+905550001111", null, null), anon),
                AuthResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }

    private PropertyResponse createPropertyAs(String token, String code, String name) {
        ResponseEntity<PropertyResponse> resp = rest.postForEntity(
                "/api/v1/properties",
                new HttpEntity<>(new CreatePropertyRequest(
                        code, name, "Sapanca", 4, new BigDecimal("10000.00"), new BigDecimal("0.30")), bearer(token)),
                PropertyResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }

    private static HttpHeaders bearer(String token) {
        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth(token);
        return h;
    }
}
