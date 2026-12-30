package com.villagov.reconciliation;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.villagov.common.ApiException;
import com.villagov.reconciliation.ReconciliationDtos.BankStatementItem;
import com.villagov.reconciliation.ReconciliationDtos.MismatchDetail;
import com.villagov.reconciliation.ReconciliationDtos.ReconciliationRunResponse;
import com.villagov.reconciliation.ReconciliationDtos.RunReconciliationRequest;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * End-of-day bank statement reconciliation engine.
 * Reconciles bank-channel (IBAN/POS) SUCCEEDED payment_intents settled within the Europe/Istanbul
 * business_date window against external bank settlement records (JSON or CSV), excluding CASH.
 */
@Service
public class ReconciliationService {

    private record LedgerBankTx(
            UUID paymentIntentId,
            String providerTxId,
            BigDecimal amountTry,
            String expectedTxType) {}

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final ZoneId businessZoneId;

    public ReconciliationService(
            JdbcClient jdbc, ObjectMapper objectMapper, Clock clock, ZoneId businessZoneId) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.businessZoneId = businessZoneId;
    }

    @Transactional
    public ReconciliationRunResponse runJson(RunReconciliationRequest request) {
        String rawSignature = serializeForHash(request.businessDate(), request.items());
        return executeRun(request.businessDate(), request.items(), sha256(rawSignature));
    }

    @Transactional
    public ReconciliationRunResponse runCsv(LocalDate businessDate, String csvContent) {
        List<BankStatementItem> items = parseCsv(csvContent);
        String hash = sha256(businessDate + "\n" + csvContent.trim());
        return executeRun(businessDate, items, hash);
    }

    private ReconciliationRunResponse executeRun(
            LocalDate businessDate, List<BankStatementItem> bankItems, String sourceFileHash) {
        UUID existingRun = jdbc.sql("SELECT id FROM reconciliation_runs WHERE source_file_hash = :hash")
                .param("hash", sourceFileHash)
                .query(UUID.class)
                .optional()
                .orElse(null);
        if (existingRun != null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "DUPLICATE_RECONCILIATION_IMPORT",
                    "This bank statement file was already reconciled under run " + existingRun);
        }

        long startNanos = System.nanoTime();
        Instant dayStartUtc = businessDate.atStartOfDay(businessZoneId).toInstant();
        Instant dayEndUtc = businessDate.plusDays(1).atStartOfDay(businessZoneId).toInstant();

        // Fetch all bank-channel (IBAN/POS) SUCCEEDED intents settled on businessDate (Europe/Istanbul)
        List<LedgerBankTx> ledgerTxs = jdbc.sql("""
                SELECT id, provider_tx_id, amount_try, kind
                  FROM payment_intents
                 WHERE status = 'SUCCEEDED'
                   AND method IN ('IBAN', 'POS')
                   AND provider_tx_id IS NOT NULL
                   AND settled_at >= :startUtc
                   AND settled_at < :endUtc
                """)
                .param("startUtc", Timestamp.from(dayStartUtc))
                .param("endUtc", Timestamp.from(dayEndUtc))
                .query((rs, rowNum) -> {
                    String kind = rs.getString("kind");
                    String expectedDir = "REFUND".equals(kind) ? "DEBIT" : "CREDIT";
                    return new LedgerBankTx(
                            rs.getObject("id", UUID.class),
                            rs.getString("provider_tx_id"),
                            rs.getBigDecimal("amount_try").setScale(2, RoundingMode.HALF_UP),
                            expectedDir);
                })
                .list();

        Map<String, LedgerBankTx> ledgerByTxId = new HashMap<>(ledgerTxs.size() * 2);
        for (LedgerBankTx tx : ledgerTxs) {
            ledgerByTxId.put(tx.providerTxId(), tx);
        }

        List<MismatchDetail> mismatches = new ArrayList<>();
        Set<String> seenBankTxIds = new HashSet<>(bankItems.size() * 2);
        Set<String> matchedLedgerTxIds = new HashSet<>();
        int matchedCount = 0;

        for (BankStatementItem item : bankItems) {
            String txId = item.providerTxId().trim();
            BigDecimal bankAmount = item.amountTry().setScale(2, RoundingMode.HALF_UP);
            String bankType = item.txType().trim().toUpperCase();

            if (!seenBankTxIds.add(txId)) {
                mismatches.add(new MismatchDetail(
                        UUID.randomUUID(),
                        MismatchType.DUPLICATE_BANK_TX,
                        txId,
                        ledgerByTxId.containsKey(txId) ? ledgerByTxId.get(txId).paymentIntentId() : null,
                        bankAmount,
                        ledgerByTxId.containsKey(txId) ? ledgerByTxId.get(txId).amountTry() : null,
                        Map.of("reason", "Duplicate provider_tx_id in bank statement", "bankTxType", bankType)));
                continue;
            }

            LedgerBankTx ledger = ledgerByTxId.get(txId);
            if (ledger == null) {
                mismatches.add(new MismatchDetail(
                        UUID.randomUUID(),
                        MismatchType.MISSING_IN_LEDGER,
                        txId,
                        null,
                        bankAmount,
                        null,
                        Map.of("reason", "Present in bank statement but missing from settled ledger", "bankTxType", bankType)));
                continue;
            }

            matchedLedgerTxIds.add(txId);

            if (!ledger.expectedTxType().equals(bankType)) {
                mismatches.add(new MismatchDetail(
                        UUID.randomUUID(),
                        MismatchType.DIRECTION_MISMATCH,
                        txId,
                        ledger.paymentIntentId(),
                        bankAmount,
                        ledger.amountTry(),
                        Map.of("expectedTxType", ledger.expectedTxType(), "bankTxType", bankType)));
            } else if (ledger.amountTry().compareTo(bankAmount) != 0) {
                mismatches.add(new MismatchDetail(
                        UUID.randomUUID(),
                        MismatchType.AMOUNT_MISMATCH,
                        txId,
                        ledger.paymentIntentId(),
                        bankAmount,
                        ledger.amountTry(),
                        Map.of("differenceTry", bankAmount.subtract(ledger.amountTry()).toPlainString())));
            } else {
                matchedCount++;
            }
        }

        for (LedgerBankTx ledger : ledgerTxs) {
            if (!matchedLedgerTxIds.contains(ledger.providerTxId())) {
                mismatches.add(new MismatchDetail(
                        UUID.randomUUID(),
                        MismatchType.MISSING_IN_BANK,
                        ledger.providerTxId(),
                        ledger.paymentIntentId(),
                        null,
                        ledger.amountTry(),
                        Map.of("reason", "Settled in ledger but absent from bank statement", "expectedTxType", ledger.expectedTxType())));
            }
        }

        long durationMs = Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);
        UUID runId = UUID.randomUUID();
        Instant now = clock.instant();

        jdbc.sql("""
                INSERT INTO reconciliation_runs (
                    id, business_date, source_file_hash, total_bank_records, total_ledger_records,
                    matched_count, mismatch_count, duration_ms, created_at
                ) VALUES (
                    :id, :bdate, :hash, :bankCnt, :ledgerCnt,
                    :matched, :mismatched, :dur, :now
                )
                """)
                .param("id", runId)
                .param("bdate", Date.valueOf(businessDate))
                .param("hash", sourceFileHash)
                .param("bankCnt", bankItems.size())
                .param("ledgerCnt", ledgerTxs.size())
                .param("matched", matchedCount)
                .param("mismatched", mismatches.size())
                .param("dur", durationMs)
                .param("now", Timestamp.from(now))
                .update();

        for (MismatchDetail m : mismatches) {
            jdbc.sql("""
                    INSERT INTO reconciliation_mismatches (
                        id, run_id, mismatch_type, provider_tx_id, payment_intent_id,
                        bank_amount_try, ledger_amount_try, details
                    ) VALUES (
                        :id, :runId, :type, :txId, :piId, :bankAmt, :ledgerAmt, CAST(:details AS jsonb)
                    )
                    """)
                    .param("id", m.id())
                    .param("runId", runId)
                    .param("type", m.mismatchType().name())
                    .param("txId", m.providerTxId())
                    .param("piId", m.paymentIntentId())
                    .param("bankAmt", m.bankAmountTry())
                    .param("ledgerAmt", m.ledgerAmountTry())
                    .param("details", toJson(m.details()))
                    .update();
        }

        return new ReconciliationRunResponse(
                runId,
                businessDate,
                sourceFileHash,
                bankItems.size(),
                ledgerTxs.size(),
                matchedCount,
                mismatches.size(),
                durationMs,
                now,
                mismatches);
    }

    public ReconciliationRunResponse getRun(UUID runId) {
        var header = jdbc.sql("""
                SELECT id, business_date, source_file_hash, total_bank_records, total_ledger_records,
                       matched_count, mismatch_count, duration_ms, created_at
                  FROM reconciliation_runs
                 WHERE id = :id
                """)
                .param("id", runId)
                .query((rs, rowNum) -> new ReconciliationRunResponse(
                        rs.getObject("id", UUID.class),
                        rs.getDate("business_date").toLocalDate(),
                        rs.getString("source_file_hash"),
                        rs.getInt("total_bank_records"),
                        rs.getInt("total_ledger_records"),
                        rs.getInt("matched_count"),
                        rs.getInt("mismatch_count"),
                        rs.getLong("duration_ms"),
                        rs.getTimestamp("created_at").toInstant(),
                        List.of()))
                .optional()
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "RECONCILIATION_RUN_NOT_FOUND", "Reconciliation run not found: " + runId));

        List<MismatchDetail> mismatches = jdbc.sql("""
                SELECT id, mismatch_type, provider_tx_id, payment_intent_id,
                       bank_amount_try, ledger_amount_try, details::text
                  FROM reconciliation_mismatches
                 WHERE run_id = :runId
                """)
                .param("runId", runId)
                .query((rs, rowNum) -> new MismatchDetail(
                        rs.getObject("id", UUID.class),
                        MismatchType.valueOf(rs.getString("mismatch_type")),
                        rs.getString("provider_tx_id"),
                        rs.getObject("payment_intent_id", UUID.class),
                        rs.getBigDecimal("bank_amount_try"),
                        rs.getBigDecimal("ledger_amount_try"),
                        fromJsonMap(rs.getString("details"))))
                .list();

        return new ReconciliationRunResponse(
                header.runId(),
                header.businessDate(),
                header.sourceFileHash(),
                header.totalBankRecords(),
                header.totalLedgerRecords(),
                header.matchedCount(),
                header.mismatchCount(),
                header.durationMs(),
                header.createdAt(),
                mismatches);
    }

    private List<BankStatementItem> parseCsv(String csv) {
        List<BankStatementItem> items = new ArrayList<>();
        String[] lines = csv.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) {
                continue;
            }
            if (i == 0 && line.toLowerCase().startsWith("provider_tx_id")) {
                continue;
            }
            String[] parts = line.split(",");
            if (parts.length < 3) {
                throw new ApiException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        "INVALID_CSV_ROW",
                        "Expected CSV format: provider_tx_id,amount_try,tx_type at line " + (i + 1));
            }
            items.add(new BankStatementItem(
                    parts[0].trim(),
                    new BigDecimal(parts[1].trim()),
                    parts[2].trim().toUpperCase()));
        }
        return items;
    }

    private String serializeForHash(LocalDate date, List<BankStatementItem> items) {
        try {
            return date + ":" + objectMapper.writeValueAsString(items);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> fromJsonMap(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            return Map.of();
        }
    }
}
