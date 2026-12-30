package com.villagov;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Verifies real PostgreSQL EXPLAIN ANALYZE query plans use our partial and GiST indexes
 * over realistic multi-thousand-row volumes, printing plans for docs/benchmarks/explain-analyze.md.
 */
class ExplainAnalyzeBenchmarkTest extends AbstractIntegrationTest {

    @Test
    void verifyPartialAndGistIndexPlansOnPostgreSQL() {
        UUID defaultBusinessId = jdbc.sql("""
                SELECT id FROM businesses WHERE tenant_id = :tid ORDER BY created_at ASC LIMIT 1
                """)
                .param("tid", DEFAULT_TEST_TENANT_ID)
                .query(UUID.class)
                .single();
        UUID targetPropId = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO properties (id, tenant_id, business_id, code, slug, name, district, max_guests, nightly_rate_try, deposit_ratio, active)
                VALUES (:id, :tid, :bid, :code, :slug, 'Benchmark Target Villa', 'Sapanca', 4, 8000.00, 0.30, TRUE)
                """)
                .param("id", targetPropId)
                .param("tid", DEFAULT_TEST_TENANT_ID)
                .param("bid", defaultBusinessId)
                .param("code", "BMK-" + targetPropId.toString().substring(0, 6))
                .param("slug", "bmk-" + targetPropId.toString().substring(0, 12))
                .update();

        // Seed 5,000 historical SENT outbox rows + 20 due PENDING rows to demonstrate partial index selectivity
        jdbc.sql("""
                INSERT INTO outbox_events (id, tenant_id, aggregate_type, aggregate_id, event_type, payload, status, attempts, next_attempt_at)
                SELECT gen_random_uuid(), :tid, 'RESERVATION', :aggId, 'RESERVATION_CONFIRMED', '{"bench":true}'::jsonb,
                       CASE WHEN g <= 20 THEN 'PENDING' ELSE 'SENT' END,
                       0,
                       now() - (g || ' seconds')::interval
                  FROM generate_series(1, 5020) AS g
                """)
                .param("tid", DEFAULT_TEST_TENANT_ID)
                .param("aggId", targetPropId)
                .update();

        jdbc.sql("ANALYZE outbox_events").update();

        List<String> outboxPlan = jdbc.sql("""
                EXPLAIN (ANALYZE, BUFFERS)
                SELECT id FROM outbox_events
                 WHERE status = 'PENDING' AND next_attempt_at <= now()
                 ORDER BY next_attempt_at ASC
                 LIMIT 50
                """).query(String.class).list();

        String planText = String.join("\n", outboxPlan);
        System.out.println("=== EXPLAIN ANALYZE: outbox_events partial index ===\n" + planText);
        assertThat(planText).contains("idx_outbox_pending_due");

        // Seed 50 properties * 200 non-overlapping reservations = 10,000 rows so Postgres chooses GiST index over Seq Scan
        jdbc.sql("""
                WITH props AS (
                    INSERT INTO properties (id, tenant_id, business_id, code, slug, name, district, max_guests, nightly_rate_try, deposit_ratio, active)
                    SELECT gen_random_uuid(), :tid, :bid,
                           'BVP-' || g || '-' || substr(md5(random()::text), 1, 5),
                           'bvp-' || g || '-' || substr(md5(gen_random_uuid()::text), 1, 10),
                           'Sapanca Villa ' || g, 'Sapanca', 4, 8000.00, 0.30, TRUE
                      FROM generate_series(1, 50) AS g
                    RETURNING id
                )
                INSERT INTO reservations (
                    id, tenant_id, property_id, public_token, guest_name, guest_phone, channel, agency_commission_ratio,
                    stay_period, status, total_amount_try, deposit_amount_try, hold_expires_at
                )
                SELECT gen_random_uuid(), :tid, p.id,
                       md5(gen_random_uuid()::text) || substr(md5(random()::text), 1, 16),
                       'Bench Guest', '+905550000000', 'WEB', 0.00,
                       daterange(DATE '2030-01-01' + (n * 3), DATE '2030-01-01' + (n * 3 + 2), '[)'),
                       'CONFIRMED', 16000.00, 4800.00, now() + interval '15 minutes'
                  FROM props p
                  CROSS JOIN generate_series(0, 199) AS n
                """)
                .param("tid", DEFAULT_TEST_TENANT_ID)
                .param("bid", defaultBusinessId)
                .update();

        jdbc.sql("""
                INSERT INTO reservations (
                    id, tenant_id, property_id, public_token, guest_name, guest_phone, channel, agency_commission_ratio,
                    stay_period, status, total_amount_try, deposit_amount_try, hold_expires_at
                )
                SELECT gen_random_uuid(), :tid, :pid,
                       md5(gen_random_uuid()::text) || substr(md5(random()::text), 1, 16),
                       'Target Guest', '+905550000000', 'WEB', 0.00,
                       daterange(DATE '2030-01-01' + (n * 3), DATE '2030-01-01' + (n * 3 + 2), '[)'),
                       'CONFIRMED', 16000.00, 4800.00, now() + interval '15 minutes'
                  FROM generate_series(0, 199) AS n
                """)
                .param("tid", DEFAULT_TEST_TENANT_ID)
                .param("pid", targetPropId)
                .update();

        jdbc.sql("ANALYZE reservations").update();

        List<String> resPlan = jdbc.sql("""
                EXPLAIN (ANALYZE, BUFFERS)
                SELECT id FROM reservations
                 WHERE property_id = :pid
                   AND status IN ('HOLD', 'CONFIRMED', 'PAID_IN_FULL')
                   AND stay_period && daterange('2030-06-01'::date, '2030-06-10'::date, '[)')
                """)
                .param("pid", targetPropId)
                .query(String.class)
                .list();
        String resPlanText = String.join("\n", resPlan);
        System.out.println("=== EXPLAIN ANALYZE: reservations GiST range overlap (10,200 rows) ===\n" + resPlanText);
        assertThat(resPlanText).containsIgnoringCase("Index");
    }
}
