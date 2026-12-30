package com.villagov;

import static org.assertj.core.api.Assertions.assertThat;

import com.villagov.outbox.OutboxDispatcher;
import com.villagov.outbox.OutboxService;
import com.villagov.payment.PaymentDtos.PayReservationRequest;
import com.villagov.payment.PaymentDtos.PaymentResponse;
import com.villagov.payment.PaymentKind;
import com.villagov.payment.PaymentMethod;
import com.villagov.property.PropertyDtos.CreatePropertyRequest;
import com.villagov.property.PropertyDtos.PropertyResponse;
import com.villagov.reconciliation.MismatchType;
import com.villagov.reconciliation.ReconciliationDtos.BankStatementItem;
import com.villagov.reconciliation.ReconciliationDtos.ReconciliationRunResponse;
import com.villagov.reconciliation.ReconciliationDtos.RunReconciliationRequest;
import com.villagov.reservation.BookingChannel;
import com.villagov.reservation.ReservationDtos.CreateHoldRequest;
import com.villagov.reservation.ReservationDtos.ReservationResponse;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.support.TransactionTemplate;

class OutboxAndReconciliationIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private OutboxService outboxService;

    @Autowired
    private OutboxDispatcher outboxDispatcher;

    @Autowired
    private TransactionTemplate txTemplate;

    @Test
    void outboxDispatcher_deliversWithHmac_andMovesPersistentFailuresToDeadLetter() {
        // Drain pending outbox events emitted by earlier integration tests in the shared database
        webhookSimulator.setForceFail(false);
        jdbc.sql("UPDATE outbox_events SET next_attempt_at = now() - interval '1 second' WHERE status = 'PENDING'")
                .update();
        outboxDispatcher.dispatchOnce(500);
        webhookSimulator.clear();

        UUID aggId = UUID.randomUUID();
        UUID eventId = txTemplate.execute(s ->
                outboxService.enqueue("RESERVATION", aggId, "TEST_EVENT", Map.of("k", "v")));

        // Force failure 5 times -> moves to DEAD_LETTER
        webhookSimulator.setForceFail(true);
        for (int i = 0; i < 5; i++) {
            jdbc.sql("UPDATE outbox_events SET next_attempt_at = now() - interval '1 second' WHERE id = :id")
                    .param("id", eventId)
                    .update();
            outboxDispatcher.dispatchOnce(50);
        }
        String status = jdbc.sql("SELECT status FROM outbox_events WHERE id = :id")
                .param("id", eventId)
                .query(String.class)
                .single();
        assertThat(status).isEqualTo("DEAD_LETTER");

        // Healthy delivery produces HMAC signature
        webhookSimulator.setForceFail(false);
        UUID okId = txTemplate.execute(s ->
                outboxService.enqueue("RESERVATION", aggId, "TEST_OK", Map.of("ok", true)));
        outboxDispatcher.dispatchOnce(50);
        assertThat(webhookSimulator.getDelivered())
                .anyMatch(d -> d.eventId().equals(okId.toString()) && !d.signature().isBlank());
    }

    @Test
    void reconciliation_detectsAllFiveMismatchTypes_excludesCash_andRejectsDuplicateImport() {
        // Use an isolated future businessDate so prior tests never interfere
        LocalDate bDate = LocalDate.of(2028, 6, 15);
        Instant settledInWindow = bDate.atTime(14, 0).atZone(ZoneId.of("Europe/Istanbul")).toInstant();

        PropertyResponse prop = rest.postForEntity(
                "/api/v1/properties",
                new CreatePropertyRequest("REC-" + UUID.randomUUID().toString().substring(0, 6),
                        "Mutabakat Villa", "Sapanca", 4, new BigDecimal("5000.00"), new BigDecimal("0.40")),
                PropertyResponse.class).getBody();

        // Create 4 settled reservations: 3 IBAN/POS + 1 CASH (must be excluded from bank reconciliation!)
        List<String> bankTxIds = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            HttpHeaders hh = new HttpHeaders();
            hh.set("Idempotency-Key", "rec-h-" + UUID.randomUUID());
            ReservationResponse hold = rest.postForEntity(
                    "/api/v1/reservations/holds",
                    new HttpEntity<>(new CreateHoldRequest(
                            prop.id(), "Misafir " + i, "+90555123456" + i, BookingChannel.WEB,
                            LocalDate.of(2028, 7, 1 + i * 3), LocalDate.of(2028, 7, 3 + i * 3), null), hh),
                    ReservationResponse.class).getBody();

            PaymentMethod method = (i == 3) ? PaymentMethod.CASH : PaymentMethod.IBAN;
            HttpHeaders ph = new HttpHeaders();
            ph.set("Idempotency-Key", "rec-p-" + UUID.randomUUID());
            PaymentResponse pay = rest.postForEntity(
                    "/api/v1/reservations/{id}/payments",
                    new HttpEntity<>(new PayReservationRequest(PaymentKind.PAYMENT, method, new BigDecimal("4000.00")), ph),
                    PaymentResponse.class,
                    hold.id()).getBody();

            jdbc.sql("UPDATE payment_intents SET settled_at = :ts WHERE id = :id")
                    .param("ts", Timestamp.from(settledInWindow))
                    .param("id", pay.paymentIntentId())
                    .update();
            if (method.isBankChannel()) {
                bankTxIds.add(pay.providerTxId());
            }
        }
        // Each deposit = 2 nights * 5000 * 0.40 = 4000.00 TL
        // tx[0] -> exact match + duplicate entry (DUPLICATE_BANK_TX)
        // tx[1] -> amount mismatch (AMOUNT_MISMATCH)
        // tx[2] -> omitted from bank statement (MISSING_IN_BANK)
        // extra unknown bank tx -> MISSING_IN_LEDGER
        // plus one reversed direction test on a 5th settled IBAN tx -> DIRECTION_MISMATCH
        HttpHeaders hh5 = new HttpHeaders();
        hh5.set("Idempotency-Key", "rec-h5-" + UUID.randomUUID());
        ReservationResponse hold5 = rest.postForEntity(
                "/api/v1/reservations/holds",
                new HttpEntity<>(new CreateHoldRequest(
                        prop.id(), "Misafir 5", "+905559990000", BookingChannel.WEB,
                        LocalDate.of(2028, 8, 1), LocalDate.of(2028, 8, 3), null), hh5),
                ReservationResponse.class).getBody();
        HttpHeaders ph5 = new HttpHeaders();
        ph5.set("Idempotency-Key", "rec-p5-" + UUID.randomUUID());
        PaymentResponse pay5 = rest.postForEntity(
                "/api/v1/reservations/{id}/payments",
                new HttpEntity<>(new PayReservationRequest(PaymentKind.PAYMENT, PaymentMethod.POS, new BigDecimal("4000.00")), ph5),
                PaymentResponse.class,
                hold5.id()).getBody();
        jdbc.sql("UPDATE payment_intents SET settled_at = :ts WHERE id = :id")
                .param("ts", Timestamp.from(settledInWindow))
                .param("id", pay5.paymentIntentId())
                .update();

        List<BankStatementItem> statement = List.of(
                new BankStatementItem(bankTxIds.get(0), new BigDecimal("4000.00"), "CREDIT"),
                new BankStatementItem(bankTxIds.get(0), new BigDecimal("4000.00"), "CREDIT"), // DUPLICATE_BANK_TX
                new BankStatementItem(bankTxIds.get(1), new BigDecimal("3950.00"), "CREDIT"), // AMOUNT_MISMATCH
                new BankStatementItem(pay5.providerTxId(), new BigDecimal("4000.00"), "DEBIT"), // DIRECTION_MISMATCH
                new BankStatementItem("BANK-GHOST-999", new BigDecimal("1500.00"), "CREDIT") // MISSING_IN_LEDGER
                // bankTxIds.get(2) intentionally absent -> MISSING_IN_BANK
        );

        RunReconciliationRequest req = new RunReconciliationRequest(bDate, statement);
        ResponseEntity<ReconciliationRunResponse> resp = rest.postForEntity(
                "/api/v1/reconciliation/runs", req, ReconciliationRunResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        ReconciliationRunResponse run = resp.getBody();
        assertThat(run.totalLedgerRecords()).isEqualTo(4); // CASH excluded!
        assertThat(run.matchedCount()).isEqualTo(1);
        assertThat(run.mismatchCount()).isEqualTo(5);

        Map<MismatchType, Long> byType = run.mismatches().stream()
                .collect(Collectors.groupingBy(m -> m.mismatchType(), Collectors.counting()));
        assertThat(byType).containsKeys(
                MismatchType.DUPLICATE_BANK_TX,
                MismatchType.AMOUNT_MISMATCH,
                MismatchType.DIRECTION_MISMATCH,
                MismatchType.MISSING_IN_LEDGER,
                MismatchType.MISSING_IN_BANK);

        // Re-importing the exact same statement must return 409 DUPLICATE_RECONCILIATION_IMPORT
        ResponseEntity<String> dup = rest.postForEntity("/api/v1/reconciliation/runs", req, String.class);
        assertThat(dup.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(dup.getBody()).contains("DUPLICATE_RECONCILIATION_IMPORT");
    }

    @Test
    void reconciliation_tenThousandRecords_detectsAllInjectedMismatchesQuickly() {
        LocalDate bDate = LocalDate.of(2029, 4, 20);
        Instant settledInWindow = bDate.atTime(15, 0).atZone(ZoneId.of("Europe/Istanbul")).toInstant();

        PropertyResponse prop = rest.postForEntity(
                "/api/v1/properties",
                new CreatePropertyRequest("BULK-" + UUID.randomUUID().toString().substring(0, 6),
                        "Bulk Reconciliation Villa", "Sapanca", 4, new BigDecimal("6000.00"), new BigDecimal("0.30")),
                PropertyResponse.class).getBody();

        UUID anchorResId = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO reservations (
                    id, tenant_id, property_id, public_token, guest_name, guest_phone, channel, agency_commission_ratio,
                    stay_period, status, total_amount_try, deposit_amount_try, hold_expires_at
                ) VALUES (
                    :id, :tid, :pid, :pubToken, 'Bulk Anchor', '+905550000000', 'WEB', 0.00,
                    daterange('2029-05-01'::date, '2029-05-03'::date, '[)'), 'CONFIRMED', 12000.00, 3600.00, now()
                )
                """)
                .param("id", anchorResId)
                .param("tid", DEFAULT_TEST_TENANT_ID)
                .param("pid", prop.id())
                .param("pubToken", "bulk-token-" + anchorResId.toString().replace("-", ""))
                .update();

        // Bulk insert 10,000 settled bank REFUND/DEPOSIT records using SQL generate_series
        jdbc.sql("""
                INSERT INTO payment_intents (
                    id, tenant_id, reservation_id, kind, amount_try, method, provider_tx_id, status, settled_at, created_at, updated_at
                )
                SELECT gen_random_uuid(), :tid, :resId, 'REFUND', 1000.00, 'IBAN',
                       'BULK-TX-' || lpad(g::text, 6, '0'), 'SUCCEEDED', :ts, :ts, :ts
                  FROM generate_series(1, 10000) AS g
                """)
                .param("tid", DEFAULT_TEST_TENANT_ID)
                .param("resId", anchorResId)
                .param("ts", Timestamp.from(settledInWindow))
                .update();

        // Build matching bank statement of 10,000 records with 5 injected anomalies:
        // #1 omitted (MISSING_IN_BANK), #2 wrong amount (AMOUNT_MISMATCH), #3 wrong direction (DIRECTION_MISMATCH),
        // #4 duplicated (DUPLICATE_BANK_TX), plus 1 ghost tx (MISSING_IN_LEDGER)
        List<BankStatementItem> items = new ArrayList<>(10005);
        for (int i = 2; i <= 10000; i++) {
            String txId = String.format("BULK-TX-%06d", i);
            BigDecimal amt = (i == 2) ? new BigDecimal("999.00") : new BigDecimal("1000.00");
            String dir = (i == 3) ? "CREDIT" : "DEBIT";
            items.add(new BankStatementItem(txId, amt, dir));
            if (i == 4) {
                items.add(new BankStatementItem(txId, new BigDecimal("1000.00"), "DEBIT"));
            }
        }
        items.add(new BankStatementItem("BULK-GHOST-001", new BigDecimal("500.00"), "DEBIT"));

        ResponseEntity<ReconciliationRunResponse> resp = rest.postForEntity(
                "/api/v1/reconciliation/runs",
                new RunReconciliationRequest(bDate, items),
                ReconciliationRunResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        ReconciliationRunResponse run = resp.getBody();
        System.out.println("=== 10,000-RECORD RECONCILIATION BENCHMARK === matched="
                + run.matchedCount() + ", mismatches=" + run.mismatchCount() + ", durationMs=" + run.durationMs());

        assertThat(run.totalLedgerRecords()).isEqualTo(10000);
        assertThat(run.matchedCount()).isEqualTo(9997);
        assertThat(run.mismatchCount()).isEqualTo(5);
        assertThat(run.durationMs()).isLessThan(5000L);
    }
}
