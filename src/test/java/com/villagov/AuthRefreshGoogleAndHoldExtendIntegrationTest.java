package com.villagov;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.villagov.auth.AuthDtos.AuthResponse;
import com.villagov.auth.AuthDtos.ChangePasswordRequest;
import com.villagov.auth.AuthDtos.GoogleLoginRequest;
import com.villagov.auth.AuthDtos.GoogleLoginResponse;
import com.villagov.auth.AuthDtos.LoginRequest;
import com.villagov.auth.AuthDtos.RefreshTokenRequest;
import com.villagov.auth.AuthDtos.RegisterOperatorRequest;
import com.villagov.auth.AuthService;
import com.villagov.auth.GoogleJwksTokenVerifier;
import com.villagov.auth.GoogleTokenVerifier.VerifiedGoogleUser;
import com.villagov.auth.JwtService;
import com.villagov.auth.TokenStateService;
import com.villagov.business.BusinessDtos.BusinessResponse;
import com.villagov.business.BusinessDtos.UpdateBusinessRequest;
import com.villagov.business.BusinessService;
import com.villagov.common.ApiException;
import com.villagov.payment.PaymentDtos.PayReservationRequest;
import com.villagov.payment.PaymentMethod;
import com.villagov.property.PropertyDtos.CreatePropertyRequest;
import com.villagov.property.PropertyDtos.PropertyResponse;
import com.villagov.publicapi.PublicBookingController.PublicReservationView;
import com.villagov.reservation.BookingChannel;
import com.villagov.reservation.ReservationDtos.CreateHoldRequest;
import com.villagov.reservation.ReservationDtos.ExtendHoldRequest;
import com.villagov.reservation.ReservationDtos.ReservationResponse;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;

class AuthRefreshGoogleAndHoldExtendIntegrationTest extends AbstractIntegrationTest {

    private static final ZoneId ISTANBUL = ZoneId.of("Europe/Istanbul");
    private static final Base64.Encoder B64_URL = Base64.getUrlEncoder().withoutPadding();

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private TokenStateService tokenStateService;

    @Autowired
    private BusinessService businessService;

    @Test
    void refreshRotation_replayDetection_logoutAndPasswordChange_revokeTokens() {
        String email = "rt-" + UUID.randomUUID() + "@test.local";
        HttpHeaders anon = new HttpHeaders();
        anon.set("X-Test-Anonymous", "true");

        ResponseEntity<AuthResponse> regResp = rest.postForEntity(
                "/api/v1/auth/register",
                new HttpEntity<>(new RegisterOperatorRequest(
                        "Refresh Test Villa", "Refresh Op", email, "IlkSifre2026!", null, null, null), anon),
                AuthResponse.class);
        assertThat(regResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(regResp.getBody()).isNotNull();
        String rt1 = regResp.getBody().refreshToken();
        assertThat(rt1).isNotBlank();

        // 1. Refresh rotates rt1 -> rt2
        ResponseEntity<AuthResponse> ref1 = rest.postForEntity(
                "/api/v1/auth/refresh",
                new HttpEntity<>(new RefreshTokenRequest(rt1), anon),
                AuthResponse.class);
        assertThat(ref1.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ref1.getBody()).isNotNull();
        String rt2 = ref1.getBody().refreshToken();
        assertThat(rt2).isNotBlank().isNotEqualTo(rt1);
        assertThat(ref1.getBody().accessToken()).isNotBlank();

        // 2. Replay attack with revoked rt1 fails with 401 AND revokes rt2
        ResponseEntity<String> replay = rest.postForEntity(
                "/api/v1/auth/refresh",
                new HttpEntity<>(new RefreshTokenRequest(rt1), anon),
                String.class);
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(replay.getBody()).contains("INVALID_REFRESH_TOKEN");

        ResponseEntity<String> rt2AfterReplay = rest.postForEntity(
                "/api/v1/auth/refresh",
                new HttpEntity<>(new RefreshTokenRequest(rt2), anon),
                String.class);
        assertThat(rt2AfterReplay.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // 3. Fresh login -> logout revokes refresh token
        AuthResponse login1 = rest.postForEntity(
                "/api/v1/auth/login",
                new HttpEntity<>(new LoginRequest(email, "IlkSifre2026!"), anon),
                AuthResponse.class).getBody();
        assertThat(login1).isNotNull();
        ResponseEntity<String> outResp = rest.postForEntity(
                "/api/v1/auth/logout",
                new HttpEntity<>(new RefreshTokenRequest(login1.refreshToken()), anon),
                String.class);
        assertThat(outResp.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<String> afterLogout = rest.postForEntity(
                "/api/v1/auth/refresh",
                new HttpEntity<>(new RefreshTokenRequest(login1.refreshToken()), anon),
                String.class);
        assertThat(afterLogout.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // 4. Password change revokes active refresh token too
        AuthResponse login2 = rest.postForEntity(
                "/api/v1/auth/login",
                new HttpEntity<>(new LoginRequest(email, "IlkSifre2026!"), anon),
                AuthResponse.class).getBody();
        HttpHeaders auth2 = new HttpHeaders();
        auth2.setBearerAuth(login2.accessToken());
        ResponseEntity<String> changed = rest.postForEntity(
                "/api/v1/auth/change-password",
                new HttpEntity<>(new ChangePasswordRequest("IlkSifre2026!", "YeniSifre2026!"), auth2),
                String.class);
        assertThat(changed.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<String> afterPwdChange = rest.postForEntity(
                "/api/v1/auth/refresh",
                new HttpEntity<>(new RefreshTokenRequest(login2.refreshToken()), anon),
                String.class);
        assertThat(afterPwdChange.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void googleJwksVerifierAndAuthService_verifyRs256_onboardNewAndAutoLinkExistingOperator() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair kp = kpg.generateKeyPair();
        RSAPublicKey pub = (RSAPublicKey) kp.getPublic();
        String kid = "test-key-1";
        String clientId = "villagov-test-client.apps.googleusercontent.com";

        String jwksJson = objectMapper.writeValueAsString(Map.of(
                "keys", List.of(Map.of(
                        "kty", "RSA",
                        "kid", kid,
                        "alg", "RS256",
                        "use", "sig",
                        "n", unsignedBase64Url(pub.getModulus()),
                        "e", unsignedBase64Url(pub.getPublicExponent())))));

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/certs", exchange -> {
            byte[] bytes = jwksJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();

        try {
            String jwksUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/certs";
            Clock clock = Clock.systemUTC();
            GoogleJwksTokenVerifier verifier = new GoogleJwksTokenVerifier(objectMapper, clock, clientId, jwksUrl);
            AuthService authService = new AuthService(
                    jdbc, passwordEncoder, jwtService, tokenStateService, businessService, verifier, clock, 30);

            String newEmail = "google-new-" + UUID.randomUUID() + "@gmail.com";
            String newSub = "sub-" + UUID.randomUUID();
            long futureExp = clock.instant().plusSeconds(600).getEpochSecond();

            String validToken = signRs256(kp, kid, "https://accounts.google.com", clientId, newSub, newEmail, "Google Sahip", true, futureExp);
            VerifiedGoogleUser verified = verifier.verify(validToken);
            assertThat(verified.subject()).isEqualTo(newSub);
            assertThat(verified.email()).isEqualTo(newEmail.toLowerCase());

            // Reject wrong audience
            String wrongAud = signRs256(kp, kid, "https://accounts.google.com", "other-client", newSub, newEmail, "X", true, futureExp);
            assertThatThrownBy(() -> verifier.verify(wrongAud))
                    .isInstanceOf(ApiException.class)
                    .extracting("code")
                    .isEqualTo("INVALID_GOOGLE_TOKEN");

            // Reject expired token
            String expired = signRs256(kp, kid, "https://accounts.google.com", clientId, newSub, newEmail, "X", true, clock.instant().minusSeconds(60).getEpochSecond());
            assertThatThrownBy(() -> verifier.verify(expired))
                    .isInstanceOf(ApiException.class)
                    .extracting("code")
                    .isEqualTo("INVALID_GOOGLE_TOKEN");

            // Reject tampered signature
            String tampered = validToken.substring(0, validToken.length() - 3) + (validToken.endsWith("AAA") ? "BBB" : "AAA");
            assertThatThrownBy(() -> verifier.verify(tampered))
                    .isInstanceOf(ApiException.class)
                    .extracting("code")
                    .isEqualTo("INVALID_GOOGLE_TOKEN");

            // Reject unverified email
            String unverified = signRs256(kp, kid, "https://accounts.google.com", clientId, newSub, newEmail, "X", false, futureExp);
            assertThatThrownBy(() -> verifier.verify(unverified))
                    .isInstanceOf(ApiException.class)
                    .extracting("code")
                    .isEqualTo("INVALID_GOOGLE_TOKEN");

            // First Google sign-in for brand new user asks for businessName
            GoogleLoginResponse step1 = authService.googleLogin(new GoogleLoginRequest(validToken, null, null));
            assertThat(step1.needsBusinessSetup()).isTrue();
            assertThat(step1.auth()).isNull();

            // Completing onboarding creates tenant, business, operator, OAuth link, and refresh token
            GoogleLoginResponse step2 = authService.googleLogin(
                    new GoogleLoginRequest(validToken, "Sapanca Google Villa", "+90 532 100 20 30"));
            assertThat(step2.needsBusinessSetup()).isFalse();
            assertThat(step2.auth()).isNotNull();
            assertThat(step2.auth().refreshToken()).isNotBlank();
            assertThat(step2.auth().tenant().name()).isEqualTo("Sapanca Google Villa");

            // Subsequent Google login returns same user directly
            GoogleLoginResponse step3 = authService.googleLogin(new GoogleLoginRequest(validToken, null, null));
            assertThat(step3.needsBusinessSetup()).isFalse();
            assertThat(step3.auth().user().id()).isEqualTo(step2.auth().user().id());

            // Auto-link existing email/password operator on first Google sign-in
            String existingEmail = "link-" + UUID.randomUUID() + "@test.local";
            HttpHeaders anon = new HttpHeaders();
            anon.set("X-Test-Anonymous", "true");
            AuthResponse existingReg = rest.postForEntity(
                    "/api/v1/auth/register",
                    new HttpEntity<>(new RegisterOperatorRequest(
                            "Mevcut Villa", "Mevcut Op", existingEmail, "GucluSifre2026!", null, null, null), anon),
                    AuthResponse.class).getBody();
            String linkSub = "sub-link-" + UUID.randomUUID();
            String linkToken = signRs256(kp, kid, "https://accounts.google.com", clientId, linkSub, existingEmail, "Mevcut Op", true, futureExp);
            GoogleLoginResponse linked = authService.googleLogin(new GoogleLoginRequest(linkToken, null, null));
            assertThat(linked.needsBusinessSetup()).isFalse();
            assertThat(linked.auth().user().id()).isEqualTo(existingReg.user().id());

            // Different Google subject claiming the same already-linked email must be rejected (409 OAUTH_ACCOUNT_CONFLICT)
            String conflictingSub = "sub-conflict-" + UUID.randomUUID();
            String conflictingToken = signRs256(
                    kp, kid, "https://accounts.google.com", clientId, conflictingSub, existingEmail, "Other", true, futureExp);
            assertThatThrownBy(() -> authService.googleLogin(new GoogleLoginRequest(conflictingToken, null, null)))
                    .isInstanceOf(ApiException.class)
                    .extracting("code")
                    .isEqualTo("OAUTH_ACCOUNT_CONFLICT");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void extendHold_extendsDefaultAndCustomDurations_blocksConfirmedAndCapsAt24Hours() {
        PropertyResponse prop = createProperty("EXT-" + UUID.randomUUID().toString().substring(0, 8));
        LocalDate checkIn = LocalDate.now(ISTANBUL).plusDays(20);
        ReservationResponse hold = createHold(prop.id(), checkIn, checkIn.plusDays(2));

        // 1. Default extension (+120 minutes)
        Instant beforeExt = hold.holdExpiresAt();
        ResponseEntity<ReservationResponse> ext1 = rest.postForEntity(
                "/api/v1/reservations/{id}/extend-hold",
                new HttpEntity<>(new ExtendHoldRequest(null)),
                ReservationResponse.class,
                hold.id());
        assertThat(ext1.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(Duration.between(beforeExt, ext1.getBody().holdExpiresAt()).toMinutes()).isBetween(119L, 121L);

        // 2. Explicit +60 minutes
        Instant afterExt1 = ext1.getBody().holdExpiresAt();
        ResponseEntity<ReservationResponse> ext2 = rest.postForEntity(
                "/api/v1/reservations/{id}/extend-hold",
                new HttpEntity<>(new ExtendHoldRequest(60)),
                ReservationResponse.class,
                hold.id());
        assertThat(ext2.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(Duration.between(afterExt1, ext2.getBody().holdExpiresAt()).toMinutes()).isBetween(59L, 61L);

        // 3. Push expiry to +25h and verify further extension is rejected (422 HOLD_EXTENSION_LIMIT_REACHED)
        jdbc.sql("UPDATE reservations SET hold_expires_at = :cap WHERE id = :id")
                .param("cap", Timestamp.from(Instant.now().plus(Duration.ofHours(25))))
                .param("id", hold.id())
                .update();
        ResponseEntity<String> capped = rest.postForEntity(
                "/api/v1/reservations/{id}/extend-hold",
                new HttpEntity<>(new ExtendHoldRequest(120)),
                String.class,
                hold.id());
        assertThat(capped.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(capped.getBody()).contains("HOLD_EXTENSION_LIMIT_REACHED");

        // 4. Confirm reservation via cash payment -> extend-hold returns 409 HOLD_EXTEND_NOT_ALLOWED
        HttpHeaders payH = new HttpHeaders();
        payH.set("Idempotency-Key", "ext-pay-" + UUID.randomUUID());
        ResponseEntity<String> paid = rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(PaymentMethod.CASH, new java.math.BigDecimal("1000.00")), payH),
                String.class,
                hold.id());
        assertThat(paid.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<String> onConfirmed = rest.postForEntity(
                "/api/v1/reservations/{id}/extend-hold",
                new HttpEntity<>(new ExtendHoldRequest(120)),
                String.class,
                hold.id());
        assertThat(onConfirmed.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(onConfirmed.getBody()).contains("HOLD_EXTEND_NOT_ALLOWED");
    }

    @Test
    void publicReservationView_hidesIbanAndReportsExpiredForOverdueHoldAndCancelled() {
        String email = "iban-sec-" + UUID.randomUUID() + "@test.local";
        HttpHeaders anon = new HttpHeaders();
        anon.set("X-Test-Anonymous", "true");
        AuthResponse reg = rest.postForEntity(
                "/api/v1/auth/register",
                new HttpEntity<>(new RegisterOperatorRequest(
                        "IBAN Test Villa", "IBAN Op", email, "GucluSifre2026!", "+905551110099", "TR330006100519786457841326", "IBAN Test"), anon),
                AuthResponse.class).getBody();
        HttpHeaders auth = new HttpHeaders();
        auth.setBearerAuth(reg.accessToken());

        PropertyResponse prop = rest.postForEntity(
                "/api/v1/properties",
                new HttpEntity<>(new CreatePropertyRequest(
                        "IBN-" + UUID.randomUUID().toString().substring(0, 6),
                        "Villa IBAN",
                        "Sapanca",
                        4,
                        new java.math.BigDecimal("5000.00"),
                        new java.math.BigDecimal("0.30")), auth),
                PropertyResponse.class).getBody();

        LocalDate checkIn = LocalDate.now(ISTANBUL).plusDays(22);
        HttpHeaders holdHeaders = new HttpHeaders();
        holdHeaders.setBearerAuth(reg.accessToken());
        holdHeaders.set("Idempotency-Key", "iban-hold-" + UUID.randomUUID());
        ReservationResponse hold = rest.postForEntity(
                "/api/v1/reservations/holds",
                new HttpEntity<>(new CreateHoldRequest(
                        prop.id(), "Misafir", "+905552223344", BookingChannel.WHATSAPP, checkIn, checkIn.plusDays(2), null, null, null), holdHeaders),
                ReservationResponse.class).getBody();

        // While hold is active, IBAN is visible
        PublicReservationView activeView = rest.getForObject(
                "/api/v1/public/reservations/{token}", PublicReservationView.class, hold.publicToken());
        assertThat(activeView.status()).isEqualTo("HOLD");
        assertThat(activeView.ibanInfo()).isEqualTo("TR330006100519786457841326");

        // Make hold_expires_at overdue WITHOUT running sweeper -> status reports EXPIRED and IBAN is hidden
        jdbc.sql("UPDATE reservations SET hold_expires_at = :past WHERE id = :id")
                .param("past", Timestamp.from(Instant.now().minusSeconds(120)))
                .param("id", hold.id())
                .update();
        PublicReservationView overdueView = rest.getForObject(
                "/api/v1/public/reservations/{token}", PublicReservationView.class, hold.publicToken());
        assertThat(overdueView.status()).isEqualTo("EXPIRED");
        assertThat(overdueView.ibanInfo()).isNull();
    }

    @Test
    void phoneLogin_matchesUpdatedBusinessWhatsappPhone() {
        String email = "bizph-" + UUID.randomUUID() + "@test.local";
        HttpHeaders anon = new HttpHeaders();
        anon.set("X-Test-Anonymous", "true");
        AuthResponse reg = rest.postForEntity(
                "/api/v1/auth/register",
                new HttpEntity<>(new RegisterOperatorRequest(
                        "Biz Phone Villa", "Biz Op", email, "GucluSifre2026!", "+905321111111", null, null), anon),
                AuthResponse.class).getBody();

        HttpHeaders auth = new HttpHeaders();
        auth.setBearerAuth(reg.accessToken());
        BusinessResponse[] businesses = rest.exchange(
                "/api/v1/businesses", org.springframework.http.HttpMethod.GET, new HttpEntity<>(null, auth), BusinessResponse[].class).getBody();
        assertThat(businesses).isNotEmpty();

        String newPhone = "+90544" + String.format("%07d", (int) (Math.abs(System.nanoTime()) % 9_000_000L));
        ResponseEntity<BusinessResponse> updated = rest.exchange(
                "/api/v1/businesses/{id}",
                org.springframework.http.HttpMethod.PATCH,
                new HttpEntity<>(new UpdateBusinessRequest(null, newPhone, null, null), auth),
                BusinessResponse.class,
                businesses[0].id());
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<AuthResponse> loginWithNewPhone = rest.postForEntity(
                "/api/v1/auth/login",
                new HttpEntity<>(new LoginRequest(newPhone, "GucluSifre2026!"), anon),
                AuthResponse.class);
        assertThat(loginWithNewPhone.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(loginWithNewPhone.getBody().user().id()).isEqualTo(reg.user().id());
    }

    private PropertyResponse createProperty(String code) {
        CreatePropertyRequest req = new CreatePropertyRequest(
                code, "Villa " + code, "Sapanca", 4, new java.math.BigDecimal("6000.00"), new java.math.BigDecimal("0.30"));
        ResponseEntity<PropertyResponse> resp = rest.postForEntity("/api/v1/properties", req, PropertyResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }

    private ReservationResponse createHold(UUID propId, LocalDate in, LocalDate out) {
        HttpHeaders h = new HttpHeaders();
        h.set("Idempotency-Key", "ext-hold-" + UUID.randomUUID());
        CreateHoldRequest req = new CreateHoldRequest(
                propId, "Uzatma Misafir", "+905551112233", BookingChannel.WHATSAPP, in, out, null, null, null);
        ResponseEntity<ReservationResponse> resp = rest.postForEntity(
                "/api/v1/reservations/holds", new HttpEntity<>(req, h), ReservationResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }

    private String signRs256(
            KeyPair kp,
            String kid,
            String iss,
            String aud,
            String sub,
            String email,
            String name,
            boolean emailVerified,
            long exp) throws Exception {
        Map<String, Object> header = Map.of("alg", "RS256", "typ", "JWT", "kid", kid);
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", iss);
        claims.put("aud", aud);
        claims.put("sub", sub);
        claims.put("email", email);
        claims.put("name", name);
        claims.put("email_verified", emailVerified);
        claims.put("iat", Instant.now().getEpochSecond());
        claims.put("exp", exp);

        String hB64 = B64_URL.encodeToString(objectMapper.writeValueAsBytes(header));
        String pB64 = B64_URL.encodeToString(objectMapper.writeValueAsBytes(claims));
        String input = hB64 + "." + pB64;

        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(kp.getPrivate());
        sig.update(input.getBytes(StandardCharsets.US_ASCII));
        return input + "." + B64_URL.encodeToString(sig.sign());
    }

    private static String unsignedBase64Url(BigInteger val) {
        byte[] bytes = val.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            byte[] trimmed = new byte[bytes.length - 1];
            System.arraycopy(bytes, 1, trimmed, 0, trimmed.length);
            bytes = trimmed;
        }
        return B64_URL.encodeToString(bytes);
    }
}
