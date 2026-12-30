package com.villagov.auth;

import com.villagov.auth.AuthDtos.AuthResponse;
import com.villagov.auth.AuthDtos.CreateOrAssignOwnerRequest;
import com.villagov.auth.AuthDtos.RegisterOperatorRequest;
import com.villagov.business.BusinessDtos.BusinessResponse;
import com.villagov.business.BusinessDtos.CreateBusinessRequest;
import com.villagov.business.BusinessService;
import com.villagov.payment.MockBankMode;
import com.villagov.payment.PaymentDtos.PayReservationRequest;
import com.villagov.payment.PaymentMethod;
import com.villagov.payment.PaymentService;
import com.villagov.property.PropertyDtos.CreatePropertyRequest;
import com.villagov.property.PropertyDtos.PropertyResponse;
import com.villagov.property.PropertyService;
import com.villagov.reservation.BookingChannel;
import com.villagov.reservation.ReservationDtos.CreateHoldRequest;
import com.villagov.reservation.ReservationDtos.ReservationResponse;
import com.villagov.reservation.ReservationService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class DemoDataSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);

    private final JdbcClient jdbc;
    private final AuthService authService;
    private final BusinessService businessService;
    private final PropertyService propertyService;
    private final ReservationService reservationService;
    private final PaymentService paymentService;
    private final Clock clock;
    private final ZoneId businessZoneId;
    private final boolean seedEnabled;

    public DemoDataSeeder(
            JdbcClient jdbc,
            AuthService authService,
            BusinessService businessService,
            PropertyService propertyService,
            ReservationService reservationService,
            PaymentService paymentService,
            Clock clock,
            ZoneId businessZoneId,
            @Value("${villagov.seed.enabled:false}") boolean seedEnabled) {
        this.jdbc = jdbc;
        this.authService = authService;
        this.businessService = businessService;
        this.propertyService = propertyService;
        this.reservationService = reservationService;
        this.paymentService = paymentService;
        this.clock = clock;
        this.businessZoneId = businessZoneId;
        this.seedEnabled = seedEnabled;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!seedEnabled) {
            return;
        }
        Integer userCount = jdbc.sql("SELECT COUNT(*) FROM users").query(Integer.class).single();
        if (userCount != null && userCount > 0) {
            return;
        }

        AuthResponse t1 = authService.registerOperator(new RegisterOperatorRequest(
                "Sapanca Gol Konaklama",
                "Demir Isletme",
                "operator@sapancagol.com",
                "Villagov2026!",
                "+905551112233",
                "TR100006200000000012345678",
                "Sapanca Gol Turizm Ltd."));

        LocalDate today = LocalDate.ofInstant(clock.instant(), businessZoneId);
        LocalDate mon = today.getDayOfWeek() == DayOfWeek.MONDAY
                ? today
                : today.with(TemporalAdjusters.next(DayOfWeek.MONDAY));

        TenantContext.withTenant(t1.tenant().id(), () -> {
            BusinessResponse golBusiness = businessService.list().get(0);
            BusinessResponse ormanBusiness = businessService.create(new CreateBusinessRequest(
                    "Masukiye Orman Evleri",
                    "+905552223344",
                    "TR200006200000000087654321",
                    "Masukiye Konaklama Ltd."));

            PropertyResponse gol1 = propertyService.create(new CreatePropertyRequest(
                    "GOL-1",
                    "Bungalov 1",
                    "Sapanca Merkez",
                    4,
                    new BigDecimal("9500.00"),
                    new BigDecimal("0.30"),
                    "Isitmali mustakil havuz, somine ve gol manzarali ahsap bungalov.",
                    null,
                    golBusiness.id()));
            PropertyResponse gol2 = propertyService.create(new CreatePropertyRequest(
                    "GOL-2",
                    "Bungalov 2",
                    "Sapanca Merkez",
                    4,
                    new BigDecimal("9500.00"),
                    new BigDecimal("0.30"),
                    "Gol kenarinda jakuzili mustakil bungalov.",
                    null,
                    golBusiness.id()));
            propertyService.create(new CreatePropertyRequest(
                    "ORM-1",
                    "Masukiye Somineli Orman Villasi",
                    "Masukiye",
                    6,
                    new BigDecimal("13500.00"),
                    new BigDecimal("0.30"),
                    "Orman icinde genis bahceli mustakil tas-ahsap villa.",
                    null,
                    ormanBusiness.id()));

            // Gap-fill demo scenario in Sapanca Gol Konaklama:
            // Bungalov 1: Mon-Wed CONFIRMED, Wed-Fri EMPTY, Fri-Sun PAID_IN_FULL
            ReservationResponse b1First = reservationService.createHold(
                    "seed-gol1-a",
                    new CreateHoldRequest(
                            gol1.id(), "Mehmet K.", "+905321112233", BookingChannel.WHATSAPP,
                            mon, mon.plusDays(2), null, "Erken giris talep edildi")).body();
            paymentService.pay(
                    b1First.id(), "seed-pay-gol1-a",
                    new PayReservationRequest(PaymentMethod.IBAN, new BigDecimal("6000.00")),
                    MockBankMode.SUCCESS);

            ReservationResponse b1Second = reservationService.createHold(
                    "seed-gol1-b",
                    new CreateHoldRequest(
                            gol1.id(), "Selin T.", "+905334445566", BookingChannel.INSTAGRAM,
                            mon.plusDays(4), mon.plusDays(6), null, null)).body();
            paymentService.pay(
                    b1Second.id(), "seed-pay-gol1-b",
                    new PayReservationRequest(PaymentMethod.IBAN, new BigDecimal("19000.00")),
                    MockBankMode.SUCCESS);

            // Bungalov 2: Wed-Fri CONFIRMED (fits right into Bungalov 1's gap!), next Mon-Wed HOLD
            ReservationResponse b2Gap = reservationService.createHold(
                    "seed-gol2-a",
                    new CreateHoldRequest(
                            gol2.id(), "Ayse Y.", "+905427778899", BookingChannel.PHONE,
                            mon.plusDays(2), mon.plusDays(4), null, "Tasinma ornegi")).body();
            paymentService.pay(
                    b2Gap.id(), "seed-pay-gol2-a",
                    new PayReservationRequest(PaymentMethod.CASH, new BigDecimal("5000.00")),
                    MockBankMode.SUCCESS);

            reservationService.createHold(
                    "seed-gol2-hold",
                    new CreateHoldRequest(
                            gol2.id(), "Burak D.", "+905451234567", BookingChannel.WEB,
                            mon.plusDays(7), mon.plusDays(9), null, "Kapora bekleniyor"));

            authService.createOrAssignOwner(new CreateOrAssignOwnerRequest(
                    "Kaya Ailesi (Mulk Sahibi)",
                    "evsahibi@sapancagol.com",
                    "Villagov2026!",
                    List.of(gol1.id())));
            return null;
        });

        AuthResponse t2 = authService.registerOperator(new RegisterOperatorRequest(
                "Kirkpinar Doga Bungalov",
                "Yilmaz Konaklama",
                "operator@kirkpinar.com",
                "Villagov2026!",
                "+905554445566",
                "TR990006200000000098765432",
                "Kirkpinar Konaklama A.S."));

        TenantContext.withTenant(t2.tenant().id(), () -> {
            propertyService.create(new CreatePropertyRequest(
                    "KRK-1",
                    "Kirkpinar Jakuzili Bahce Bungalov",
                    "Kirkpinar",
                    4,
                    new BigDecimal("8800.00"),
                    new BigDecimal("0.35"),
                    "Kirkpinar merkezde jakuzili ve ates cukurlu mustakil bungalov.",
                    null));
            return null;
        });

        log.info(
                "Seeded local demo accounts: operator@sapancagol.com, evsahibi@sapancagol.com, operator@kirkpinar.com");
    }
}
