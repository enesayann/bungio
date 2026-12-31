package com.villagov.reconciliation;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.villagov.auth.TenantContext;
import com.villagov.common.ApiException;
import com.villagov.reconciliation.ReconciliationDtos.BankStatementItem;
import com.villagov.reconciliation.ReconciliationDtos.FallbackMatchDetail;
import com.villagov.reconciliation.ReconciliationDtos.MismatchDetail;
import com.villagov.reconciliation.ReconciliationDtos.ReconciliationRunResponse;
import com.villagov.reconciliation.ReconciliationDtos.ReconciliationRunSummary;
import com.villagov.reconciliation.ReconciliationDtos.RunReconciliationRequest;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Date;
import java.sql.Timestamp;
import java.sql.Types;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReconciliationService {

    private record LedgerBankTx(
            UUID paymentIntentId,
            String providerTxId,
            BigDecimal amountTry,
            String expectedTxType) {}

    private final JdbcClient jdbc;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final ZoneId businessZoneId;

    public ReconciliationService(
            JdbcClient jdbc,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            Clock clock,
            ZoneId businessZoneId) {
        this.jdbc = jdbc;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.businessZoneId = businessZoneId;
    }

    @Transactional
    public ReconciliationRunResponse runJson(RunReconciliationRequest request) {
        List<BankStatementItem> normalized = validateAndNormalizeItems(request.items());
        String rawSignature = serializeForHash(request.businessDate(), normalized);
        return executeRun(TenantContext.requireTenantId(), request.businessDate(), normalized, sha256(rawSignature));
    }

    @Transactional
    public ReconciliationRunResponse runCsv(LocalDate businessDate, String csvContent) {
        if (csvContent == null || csvContent.isBlank()) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "EMPTY_CSV_STATEMENT",
                    "CSV statement body must not be empty.");
        }
        List<BankStatementItem> items = validateAndNormalizeItems(parseCsv(csvContent));
        String hash = sha256(businessDate + "\n" + csvContent.trim());
        return executeRun(TenantContext.requireTenantId(), businessDate, items, hash);
    }

    public List<ReconciliationRunSummary> listRuns(int limit) {
        UUID tenantId = TenantContext.requireTenantId();
        int clamped = Math.max(1, Math.min(limit, 100));
        return jdbc.sql("""
                SELECT id, business_date, source_file_hash, total_bank_records, total_ledger_records,
                       matched_count, fallback_matched_count, mismatch_count, duration_ms, created_at
                  FROM reconciliation_runs
                 WHERE tenant_id = :tenantId
                 ORDER BY created_at DESC
                 LIMIT :limit
                """)
                .param("tenantId", tenantId)
                .param("limit", clamped)
                .query((rs, rowNum) -> new ReconciliationRunSummary(
                        rs.getObject("id", UUID.class),
                        rs.getDate("business_date").toLocalDate(),
                        rs.getString("source_file_hash"),
                        rs.getInt("total_bank_records"),
                        rs.getInt("total_ledger_records"),
                        rs.getInt("matched_count"),
                        rs.getInt("fallback_matched_count"),
                        rs.getInt("mismatch_count"),
                        rs.getLong("duration_ms"),
                        rs.getTimestamp("created_at").toInstant()))
                .list();
    }

    private ReconciliationRunResponse executeRun(
            UUID tenantId, LocalDate businessDate, List<BankStatementItem> bankItems, String sourceFileHash) {
        UUID existingRun = jdbc.sql("""
                SELECT id FROM reconciliation_runs
                 WHERE tenant_id = :tenantId AND source_file_hash = :hash
                """)
                .param("tenantId", tenantId)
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

        List<LedgerBankTx> ledgerTxs = jdbc.sql("""
                SELECT pi.id, pi.provider_tx_id, pi.amount_try, pi.kind
                  FROM payment_intents pi
                 WHERE pi.tenant_id = :tenantId
                   AND pi.status = 'SUCCEEDED'
                   AND pi.method IN ('IBAN', 'POS')
                   AND pi.kind <> 'REVERSAL'
                   AND NOT EXISTS (
                       SELECT 1
                         FROM payment_intents rev
                        WHERE rev.reversed_intent_id = pi.id
                          AND rev.kind = 'REVERSAL'
                          AND rev.status = 'SUCCEEDED'
                   )
                   AND pi.settled_at >= :startUtc
                   AND pi.settled_at < :endUtc
                 ORDER BY pi.settled_at ASC, pi.id ASC
                """)
                .param("tenantId", tenantId)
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
        List<LedgerBankTx> manualFallbackPool = new ArrayList<>();
        for (LedgerBankTx tx : ledgerTxs) {
            if (tx.providerTxId() != null && !tx.providerTxId().isBlank()) {
                ledgerByTxId.put(tx.providerTxId(), tx);
            } else {
                manualFallbackPool.add(tx);
            }
        }

        // Pre-compute (txType, amount) multiplicities to flag ambiguous fallback matches
        Map<String, Integer> ledgerFallbackCounts = new HashMap<>();
        for (LedgerBankTx tx : manualFallbackPool) {
            String key = tx.expectedTxType() + "|" + tx.amountTry().toPlainString();
            ledgerFallbackCounts.merge(key, 1, Integer::sum);
        }
        Map<String, Integer> bankUnrefCounts = new HashMap<>();
        Set<String> previewBankTxIds = new HashSet<>(bankItems.size() * 2);
        for (BankStatementItem item : bankItems) {
            if (!previewBankTxIds.add(item.providerTxId())) {
                continue;
            }
            if (!ledgerByTxId.containsKey(item.providerTxId())) {
                String key = item.txType() + "|" + item.amountTry().toPlainString();
                bankUnrefCounts.merge(key, 1, Integer::sum);
            }
        }

        List<MismatchDetail> mismatches = new ArrayList<>();
        List<FallbackMatchDetail> fallbackMatches = new ArrayList<>();
        Set<String> seenBankTxIds = new HashSet<>(bankItems.size() * 2);
        Set<String> matchedLedgerTxIds = new HashSet<>();
        Set<UUID> matchedManualIntentIds = new HashSet<>();
        int matchedCount = 0;

        for (BankStatementItem item : bankItems) {
            String txId = item.providerTxId();
            BigDecimal bankAmount = item.amountTry();
            String bankType = item.txType();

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
            if (ledger != null) {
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
                continue;
            }

            // Fallback matching for manual bank payments entered without a bank reference:
            // match the first unused same-day entry with identical direction and exact amount.
            LedgerBankTx manualMatch = null;
            for (LedgerBankTx candidate : manualFallbackPool) {
                if (matchedManualIntentIds.contains(candidate.paymentIntentId())) {
                    continue;
                }
                if (candidate.expectedTxType().equals(bankType)
                        && candidate.amountTry().compareTo(bankAmount) == 0) {
                    manualMatch = candidate;
                    break;
                }
            }
            if (manualMatch != null) {
                matchedManualIntentIds.add(manualMatch.paymentIntentId());
                String key = bankType + "|" + bankAmount.toPlainString();
                boolean ambiguous = ledgerFallbackCounts.getOrDefault(key, 0) > 1
                        || bankUnrefCounts.getOrDefault(key, 0) > 1;
                fallbackMatches.add(new FallbackMatchDetail(
                        txId, manualMatch.paymentIntentId(), bankAmount, bankType, ambiguous));
                continue;
            }

            mismatches.add(new MismatchDetail(
                    UUID.randomUUID(),
                    MismatchType.MISSING_IN_LEDGER,
                    txId,
                    null,
                    bankAmount,
                    null,
                    Map.of("reason", "Present in bank statement but missing from settled ledger", "bankTxType", bankType)));
        }

        for (LedgerBankTx ledger : ledgerByTxId.values()) {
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
        for (LedgerBankTx manual : manualFallbackPool) {
            if (!matchedManualIntentIds.contains(manual.paymentIntentId())) {
                String syntheticRef = "MANUAL-" + manual.paymentIntentId().toString().substring(0, 8);
                mismatches.add(new MismatchDetail(
                        UUID.randomUUID(),
                        MismatchType.MISSING_IN_BANK,
                        syntheticRef,
                        manual.paymentIntentId(),
                        null,
                        manual.amountTry(),
                        Map.of(
                                "reason", "Manual payment without bank reference absent from bank statement",
                                "expectedTxType", manual.expectedTxType())));
            }
        }

        long durationMs = Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);
        UUID runId = UUID.randomUUID();
        Instant now = clock.instant();

        jdbc.sql("""
                INSERT INTO reconciliation_runs (
                    id, tenant_id, business_date, source_file_hash, total_bank_records, total_ledger_records,
                    matched_count, fallback_matched_count, fallback_matches, mismatch_count, duration_ms, created_at
                ) VALUES (
                    :id, :tenantId, :bdate, :hash, :bankCnt, :ledgerCnt,
                    :matched, :fallbackMatched, CAST(:fallbackJson AS jsonb), :mismatched, :dur, :now
                )
                """)
                .param("id", runId)
                .param("tenantId", tenantId)
                .param("bdate", Date.valueOf(businessDate))
                .param("hash", sourceFileHash)
                .param("bankCnt", bankItems.size())
                .param("ledgerCnt", ledgerTxs.size())
                .param("matched", matchedCount)
                .param("fallbackMatched", fallbackMatches.size())
                .param("fallbackJson", toJson(fallbackMatches))
                .param("mismatched", mismatches.size())
                .param("dur", durationMs)
                .param("now", Timestamp.from(now))
                .update();

        if (!mismatches.isEmpty()) {
            jdbcTemplate.batchUpdate(
                    """
                    INSERT INTO reconciliation_mismatches (
                        id, run_id, mismatch_type, provider_tx_id, payment_intent_id,
                        bank_amount_try, ledger_amount_try, details
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb))
                    """,
                    mismatches,
                    500,
                    (ps, m) -> {
                        ps.setObject(1, m.id());
                        ps.setObject(2, runId);
                        ps.setString(3, m.mismatchType().name());
                        ps.setString(4, m.providerTxId());
                        if (m.paymentIntentId() != null) {
                            ps.setObject(5, m.paymentIntentId());
                        } else {
                            ps.setNull(5, Types.OTHER);
                        }
                        ps.setBigDecimal(6, m.bankAmountTry());
                        ps.setBigDecimal(7, m.ledgerAmountTry());
                        ps.setString(8, toJson(m.details()));
                    });
        }

        return new ReconciliationRunResponse(
                runId,
                businessDate,
                sourceFileHash,
                bankItems.size(),
                ledgerTxs.size(),
                matchedCount,
                fallbackMatches.size(),
                mismatches.size(),
                durationMs,
                now,
                mismatches,
                fallbackMatches);
    }

    public ReconciliationRunResponse getRun(UUID runId) {
        UUID tenantId = TenantContext.requireTenantId();
        var header = jdbc.sql("""
                SELECT id, business_date, source_file_hash, total_bank_records, total_ledger_records,
                       matched_count, fallback_matched_count, fallback_matches::text,
                       mismatch_count, duration_ms, created_at
                  FROM reconciliation_runs
                 WHERE id = :id AND tenant_id = :tenantId
                """)
                .param("id", runId)
                .param("tenantId", tenantId)
                .query((rs, rowNum) -> new ReconciliationRunResponse(
                        rs.getObject("id", UUID.class),
                        rs.getDate("business_date").toLocalDate(),
                        rs.getString("source_file_hash"),
                        rs.getInt("total_bank_records"),
                        rs.getInt("total_ledger_records"),
                        rs.getInt("matched_count"),
                        rs.getInt("fallback_matched_count"),
                        rs.getInt("mismatch_count"),
                        rs.getLong("duration_ms"),
                        rs.getTimestamp("created_at").toInstant(),
                        List.of(),
                        fromFallbackJson(rs.getString("fallback_matches"))))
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
                header.fallbackMatchedCount(),
                header.mismatchCount(),
                header.durationMs(),
                header.createdAt(),
                mismatches,
                header.fallbackMatches());
    }

    private List<BankStatementItem> validateAndNormalizeItems(List<BankStatementItem> items) {
        List<BankStatementItem> normalized = new ArrayList<>(items.size());
        for (int i = 0; i < items.size(); i++) {
            BankStatementItem item = items.get(i);
            if (item == null || item.providerTxId() == null || item.providerTxId().isBlank()) {
                throw new ApiException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        "INVALID_STATEMENT_ROW",
                        "Statement row " + (i + 1) + " has a blank providerTxId.");
            }
            if (item.amountTry() == null || item.amountTry().compareTo(new BigDecimal("0.01")) < 0) {
                throw new ApiException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        "INVALID_STATEMENT_ROW",
                        "Statement row " + (i + 1) + " must have amountTry >= 0.01.");
            }
            String txType = item.txType() != null ? item.txType().trim().toUpperCase() : "";
            if (!"CREDIT".equals(txType) && !"DEBIT".equals(txType)) {
                throw new ApiException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        "INVALID_STATEMENT_ROW",
                        "Statement row " + (i + 1) + " has invalid txType '" + item.txType()
                                + "'. Allowed: CREDIT, DEBIT.");
            }
            normalized.add(new BankStatementItem(
                    item.providerTxId().trim(),
                    item.amountTry().setScale(2, RoundingMode.HALF_UP),
                    txType));
        }
        return normalized;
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
            BigDecimal amount;
            try {
                amount = new BigDecimal(parts[1].trim());
            } catch (NumberFormatException ex) {
                throw new ApiException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        "INVALID_CSV_ROW",
                        "Invalid decimal amount '" + parts[1].trim() + "' at CSV line " + (i + 1));
            }
            items.add(new BankStatementItem(parts[0].trim(), amount, parts[2].trim().toUpperCase()));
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

    private List<FallbackMatchDetail> fromFallbackJson(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            return List.of();
        }
    }
}
