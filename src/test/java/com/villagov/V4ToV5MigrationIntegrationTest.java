package com.villagov;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.villagov.auth.AuthPrincipal;
import com.villagov.auth.TenantContext;
import com.villagov.auth.UserRole;
import com.villagov.idempotency.IdempotencyService;
import com.villagov.ledger.LedgerAccountCode;
import com.villagov.ledger.LedgerDtos.PostingLine;
import com.villagov.ledger.LedgerDtos.TrialBalanceResponse;
import com.villagov.ledger.LedgerService;
import com.villagov.outbox.OutboxService;
import com.villagov.payment.CancelService;
import com.villagov.payment.PaymentDtos.CancelReservationRequest;
import com.villagov.payment.PaymentDtos.CancelReservationResponse;
import com.villagov.payment.PaymentIntentRepository;
import com.villagov.property.AvailabilityCacheService;
import com.villagov.reservation.ReservationRepository;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class V4ToV5MigrationIntegrationTest {

    private static final ZoneId ISTANBUL = ZoneId.of("Europe/Istanbul");

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("villagov_mig_test")
            .withUsername("villagov")
            .withPassword("villagov_mig_pw");

    @Test
    void upgradeFromV4ToV5_backfillsCancelRatio_allowsNullDeposit_andCancelsLegacyPaidInFullFromBookingRevenue() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());

        // 1. Migrate strictly to V4
        Flyway.configure()
                .dataSource(ds)
                .locations("classpath:db/migration")
                .target("4")
                .load()
                .migrate();

        JdbcClient jdbc = JdbcClient.create(ds);
        DataSourceTransactionManager tm = new DataSourceTransactionManager(ds);
        TransactionTemplate tx = new TransactionTemplate(tm);
        Clock clock = Clock.systemUTC();
        LedgerService ledger = new LedgerService(jdbc, clock);

        UUID tenantId = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID propId = UUID.randomUUID();
        UUID resId = UUID.randomUUID();
        UUID depIntentId = UUID.randomUUID();
        UUID remIntentId = UUID.randomUUID();

        LocalDate checkIn = LocalDate.now(ISTANBUL).plusDays(14);
        Instant settled1 = Instant.now().minusSeconds(7200);
        Instant settled2 = Instant.now().minusSeconds(3600);

        // 2. Seed legacy V4 PAID_IN_FULL reservation (DEPOSIT 5,000 + REMAINDER 15,000 = 20,000, deposit_ratio = 0.25)
        tx.executeWithoutResult(s -> {
            jdbc.sql("""
                    INSERT INTO properties (id, tenant_id, code, slug, name, district, max_guests, nightly_rate_try, deposit_ratio, active)
                    VALUES (:id, :tid, 'LEG-1', 'leg-1-mig', 'Legacy Villa', 'Sapanca', 4, 10000.00, 0.25, TRUE)
                    """)
                    .param("id", propId)
                    .param("tid", tenantId)
                    .update();

            jdbc.sql("""
                    INSERT INTO reservations (
                        id, tenant_id, property_id, public_token, guest_name, guest_phone, channel,
                        agency_commission_ratio, stay_period, status, total_amount_try, deposit_amount_try, hold_expires_at
                    ) VALUES (
                        :id, :tid, :pid, 'legacy-pub-token-000000000000000000000000000001',
                        'Eski Misafir', '+905551112233', 'WEB', 0.00,
                        daterange(:inDate, :outDate, '[)'), 'PAID_IN_FULL', 20000.00, 5000.00, :exp
                    )
                    """)
                    .param("id", resId)
                    .param("tid", tenantId)
                    .param("pid", propId)
                    .param("inDate", Date.valueOf(checkIn))
                    .param("outDate", Date.valueOf(checkIn.plusDays(2)))
                    .param("exp", Timestamp.from(settled1))
                    .update();

            jdbc.sql("""
                    INSERT INTO payment_intents (
                        id, tenant_id, reservation_id, kind, amount_try, method, provider_tx_id, status, settled_at, created_at, updated_at
                    ) VALUES
                        (:depId, :tid, :resId, 'DEPOSIT',   5000.00,  'CASH', NULL, 'SUCCEEDED', :s1, :s1, :s1),
                        (:remId, :tid, :resId, 'REMAINDER', 15000.00, 'CASH', NULL, 'SUCCEEDED', :s2, :s2, :s2)
                    """)
                    .param("depId", depIntentId)
                    .param("remId", remIntentId)
                    .param("tid", tenantId)
                    .param("resId", resId)
                    .param("s1", Timestamp.from(settled1))
                    .param("s2", Timestamp.from(settled2))
                    .update();

            ledger.postEntry(
                    tenantId,
                    "DEPOSIT_PAYMENT",
                    depIntentId,
                    "Legacy deposit",
                    List.of(
                            PostingLine.debit(LedgerAccountCode.CASH_ON_HAND, new BigDecimal("5000.00")),
                            PostingLine.credit(LedgerAccountCode.DEPOSIT_LIABILITY, new BigDecimal("5000.00"))));
            ledger.postEntry(
                    tenantId,
                    "REMAINDER_PAYMENT",
                    remIntentId,
                    "Legacy remainder",
                    List.of(
                            PostingLine.debit(LedgerAccountCode.CASH_ON_HAND, new BigDecimal("15000.00")),
                            PostingLine.debit(LedgerAccountCode.DEPOSIT_LIABILITY, new BigDecimal("5000.00")),
                            PostingLine.credit(LedgerAccountCode.BOOKING_REVENUE, new BigDecimal("20000.00"))));
        });

        // 3. Migrate from V4 to V5 specifically (V6 is verified separately)
        Flyway.configure()
                .dataSource(ds)
                .locations("classpath:db/migration")
                .target("5")
                .load()
                .migrate();

        // Verify cancel_deposit_ratio backfilled from properties.deposit_ratio
        BigDecimal backfilledRatio = jdbc.sql("SELECT cancel_deposit_ratio FROM reservations WHERE id = :id")
                .param("id", resId)
                .query(BigDecimal.class)
                .single();
        assertThat(backfilledRatio).isEqualByComparingTo("0.25");

        // Verify deposit_amount_try is now nullable
        UUID nullDepResId = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO reservations (
                    id, tenant_id, property_id, public_token, guest_name, guest_phone, channel,
                    agency_commission_ratio, stay_period, status, total_amount_try, deposit_amount_try, hold_expires_at
                ) VALUES (
                    :id, :tid, :pid, 'new-pub-token-00000000000000000000000000000002',
                    'Yeni Misafir', '+905559998877', 'WEB', 0.00,
                    daterange(:inDate, :outDate, '[)'), 'HOLD', 10000.00, NULL, :exp
                )
                """)
                .param("id", nullDepResId)
                .param("tid", tenantId)
                .param("pid", propId)
                .param("inDate", Date.valueOf(checkIn.plusDays(10)))
                .param("outDate", Date.valueOf(checkIn.plusDays(12)))
                .param("exp", Timestamp.from(Instant.now().plusSeconds(3600)))
                .update();

        // Verify LedgerService recognizes legacy REMAINDER_PAYMENT
        assertThat(ledger.hasRevenueRecognized(tenantId, resId)).isTrue();

        // 4. Cancel legacy PAID_IN_FULL reservation -> refund MUST debit BOOKING_REVENUE and balance cleanly
        ObjectMapper mapper = new ObjectMapper();
        ReservationRepository resRepo = new ReservationRepository(jdbc);
        PaymentIntentRepository intentRepo = new PaymentIntentRepository(jdbc);
        OutboxService outbox = new OutboxService(jdbc, mapper, clock);
        IdempotencyService idem = new IdempotencyService(jdbc, mapper, clock, 60, 24);
        AvailabilityCacheService noOpCache = new AvailabilityCacheService(null, mapper, 60) {
            @Override
            public void evictProperty(UUID propertyId) {}
        };
        CancelService cancelService = new CancelService(
                resRepo, intentRepo, ledger, outbox, idem, noOpCache, tx, clock, ISTANBUL, false);

        AuthPrincipal principal = new AuthPrincipal(
                UUID.randomUUID(), tenantId, "mig@test.local", "Migration Op", UserRole.OPERATOR, 1);
        TenantContext.setPrincipal(principal);
        try {
            CancelReservationResponse cxl = cancelService.cancel(
                    resId, "mig-cxl-" + resId, new CancelReservationRequest(new BigDecimal("20000.00"), new BigDecimal("20000.00")));
            assertThat(cxl.refundAmountTry()).isEqualByComparingTo("20000.00");
            assertThat(cxl.refundStatus()).isEqualTo("SUCCEEDED");

            String debitAccount = jdbc.sql("""
                    SELECT a.code
                      FROM ledger_entries e
                      JOIN ledger_lines l ON l.entry_id = e.id
                      JOIN ledger_accounts a ON a.id = l.account_id
                     WHERE e.reference_type = 'REFUND_SETTLEMENT'
                       AND e.reference_id = :refId
                       AND l.debit_try > 0
                    """)
                    .param("refId", cxl.refundIntentId())
                    .query(String.class)
                    .single();
            assertThat(debitAccount).isEqualTo("BOOKING_REVENUE");

            TrialBalanceResponse tb = ledger.getTrialBalance();
            assertThat(tb.balanced()).isTrue();
            assertThat(tb.accounts())
                    .filteredOn(a -> a.accountCode().equals("BOOKING_REVENUE"))
                    .first()
                    .extracting(a -> a.netBalanceTry())
                    .satisfies(b -> assertThat(b).isEqualByComparingTo("0.00"));
        } finally {
            TenantContext.clear();
        }
    }

    @Test
    void upgradeFromV5ToV6_createsDefaultBusinessPerTenantAndLinksAllProperties() {
        try (PostgreSQLContainer<?> migDb = new PostgreSQLContainer<>("postgres:16-alpine")
                .withDatabaseName("villagov_v6_mig_test")
                .withUsername("villagov")
                .withPassword("villagov_mig_pw")) {
            migDb.start();
            DriverManagerDataSource ds = new DriverManagerDataSource(
                    migDb.getJdbcUrl(), migDb.getUsername(), migDb.getPassword());

            Flyway.configure()
                    .dataSource(ds)
                    .locations("classpath:db/migration")
                    .target("5")
                    .load()
                    .migrate();

            JdbcClient jdbc = JdbcClient.create(ds);
            UUID tenantId = UUID.randomUUID();
            UUID propId = UUID.randomUUID();
            jdbc.sql("""
                    INSERT INTO tenants (id, name, slug, whatsapp_phone, iban_info, account_holder)
                    VALUES (:id, 'Migrasyon Isletme', :slug, '+905559990011', 'TR330006200000000011112222', 'Migrasyon Ltd.')
                    """)
                    .param("id", tenantId)
                    .param("slug", "mig-biz-" + tenantId.toString().substring(0, 6))
                    .update();
            jdbc.sql("""
                    INSERT INTO properties (id, tenant_id, code, slug, name, district, max_guests, nightly_rate_try, deposit_ratio, active)
                    VALUES (:id, :tid, 'MB-1', :slug, 'Migrasyon Villa', 'Sapanca', 4, 8000.00, 0.30, TRUE)
                    """)
                    .param("id", propId)
                    .param("tid", tenantId)
                    .param("slug", "mig-v-" + propId.toString().substring(0, 6))
                    .update();

            // Upgrade V5 -> V6 (latest)
            Flyway.configure()
                    .dataSource(ds)
                    .locations("classpath:db/migration")
                    .load()
                    .migrate();

            String iban = jdbc.sql("""
                    SELECT b.iban_info
                      FROM properties p
                      JOIN businesses b ON b.id = p.business_id AND b.tenant_id = p.tenant_id
                     WHERE p.id = :pid
                    """)
                    .param("pid", propId)
                    .query(String.class)
                    .single();
            assertThat(iban).isEqualTo("TR330006200000000011112222");

            Integer unlinked = jdbc.sql("SELECT COUNT(*) FROM properties WHERE business_id IS NULL")
                    .query(Integer.class)
                    .single();
            assertThat(unlinked).isZero();
        }
    }
}
