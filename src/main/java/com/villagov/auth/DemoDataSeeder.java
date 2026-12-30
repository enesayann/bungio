package com.villagov.auth;

import com.villagov.auth.AuthDtos.AuthResponse;
import com.villagov.auth.AuthDtos.CreateOrAssignOwnerRequest;
import com.villagov.auth.AuthDtos.RegisterOperatorRequest;
import com.villagov.property.PropertyDtos.CreatePropertyRequest;
import com.villagov.property.PropertyDtos.PropertyResponse;
import com.villagov.property.PropertyService;
import java.math.BigDecimal;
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
    private final PropertyService propertyService;
    private final boolean seedEnabled;

    public DemoDataSeeder(
            JdbcClient jdbc,
            AuthService authService,
            PropertyService propertyService,
            @Value("${villagov.seed.enabled:false}") boolean seedEnabled) {
        this.jdbc = jdbc;
        this.authService = authService;
        this.propertyService = propertyService;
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
                "Enes Isletmeci",
                "operator@sapancagol.com",
                "Villagov2026!",
                "+905551112233",
                "TR100006200000000012345678",
                "Sapanca Gol Turizm Ltd."));

        TenantContext.withTenant(t1.tenant().id(), () -> {
            PropertyResponse gol1 = propertyService.create(new CreatePropertyRequest(
                    "GOL-1",
                    "Sapanca Gol Manzarali Isitmali Bungalov",
                    "Sapanca Merkez",
                    4,
                    new BigDecimal("9500.00"),
                    new BigDecimal("0.30"),
                    "Isitmali mustakil havuz, somine ve gol manzarali ahsap bungalov.",
                    null));
            propertyService.create(new CreatePropertyRequest(
                    "ORM-1",
                    "Masukiye Somineli Orman Villasi",
                    "Masukiye",
                    6,
                    new BigDecimal("13500.00"),
                    new BigDecimal("0.30"),
                    "Orman icinde genis bahceli mustakil tas-ahsap villa.",
                    null));
            authService.createOrAssignOwner(new CreateOrAssignOwnerRequest(
                    "Ayan Ailesi (Mulk Sahibi)",
                    "evsahibi@sapancagol.com",
                    "Villagov2026!",
                    List.of(gol1.id())));
            return null;
        });

        AuthResponse t2 = authService.registerOperator(new RegisterOperatorRequest(
                "Kirkpinar Doga Bungalov",
                "Kuzen Isletmeci",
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
