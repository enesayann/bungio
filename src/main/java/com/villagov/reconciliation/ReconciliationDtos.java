package com.villagov.reconciliation;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class ReconciliationDtos {

    private ReconciliationDtos() {}

    public record BankStatementItem(
            @NotBlank String providerTxId,
            @NotNull @DecimalMin("0.01") BigDecimal amountTry,
            @NotBlank String txType) {} // CREDIT (deposit/remainder) or DEBIT (refund)

    public record RunReconciliationRequest(
            @NotNull LocalDate businessDate,
            @NotNull List<@Valid BankStatementItem> items) {}

    public record MismatchDetail(
            UUID id,
            MismatchType mismatchType,
            String providerTxId,
            UUID paymentIntentId,
            BigDecimal bankAmountTry,
            BigDecimal ledgerAmountTry,
            Map<String, Object> details) {}

    public record ReconciliationRunSummary(
            UUID runId,
            LocalDate businessDate,
            String sourceFileHash,
            int totalBankRecords,
            int totalLedgerRecords,
            int matchedCount,
            int mismatchCount,
            long durationMs,
            Instant createdAt) {}

    public record ReconciliationRunResponse(
            UUID runId,
            LocalDate businessDate,
            String sourceFileHash,
            int totalBankRecords,
            int totalLedgerRecords,
            int matchedCount,
            int mismatchCount,
            long durationMs,
            Instant createdAt,
            List<MismatchDetail> mismatches) {}
}
