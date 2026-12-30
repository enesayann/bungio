package com.villagov.ledger;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class LedgerDtos {

    private LedgerDtos() {}

    public record PostingLine(LedgerAccountCode account, BigDecimal debitTry, BigDecimal creditTry) {
        public static PostingLine debit(LedgerAccountCode account, BigDecimal amount) {
            return new PostingLine(account, amount, BigDecimal.ZERO);
        }

        public static PostingLine credit(LedgerAccountCode account, BigDecimal amount) {
            return new PostingLine(account, BigDecimal.ZERO, amount);
        }
    }

    public record AccountBalance(
            String accountCode,
            String accountName,
            String accountType,
            BigDecimal totalDebitTry,
            BigDecimal totalCreditTry,
            BigDecimal netBalanceTry) {}

    public record TrialBalanceResponse(
            BigDecimal totalDebitsTry,
            BigDecimal totalCreditsTry,
            boolean balanced,
            List<AccountBalance> accounts) {}

    public record JournalLineView(
            String accountCode,
            String accountName,
            BigDecimal debitTry,
            BigDecimal creditTry) {}

    public record JournalEntryResponse(
            UUID id,
            String referenceType,
            UUID referenceId,
            String description,
            Instant createdAt,
            List<JournalLineView> lines) {}
}
