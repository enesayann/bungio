package com.villagov.common;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import java.time.Clock;
import java.time.ZoneId;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AppConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    public ZoneId businessZoneId(
            @Value("${villagov.business-timezone:Europe/Istanbul}") String tz) {
        return ZoneId.of(tz);
    }

    @Bean
    public OpenAPI villagovOpenAPI() {
        return new OpenAPI().info(new Info()
                .title("Villagov API")
                .version("0.1.0")
                .description(
                        "Sapanca Villa & Bungalow Reservation, Double-Entry Deposit Ledger, "
                                + "Transactional Outbox, and End-of-Day Bank Reconciliation Engine."));
    }
}
