package com.villagov.ledger;

import com.villagov.ledger.LedgerDtos.AccountBalance;
import com.villagov.ledger.LedgerDtos.PostingLine;
import com.villagov.ledger.LedgerDtos.TrialBalanceResponse;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Append-only double-entry ledger service.
 * Enforces balanced entries both in Java and via PostgreSQL DEFERRABLE triggers.
 */
@Service
public class LedgerService {

    private final JdbcClient jdbc;
    private final Clock clock;

    public LedgerService(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public UUID postEntry(
            String referenceType, UUID referenceId, String description, List<PostingLine> lines) {
        if (lines == null || lines.size() < 2) {
            throw new IllegalArgumentException("A double-entry journal requires at least 2 lines.");
        }
        BigDecimal totalDebit = BigDecimal.ZERO;
        BigDecimal totalCredit = BigDecimal.ZERO;
        for (PostingLine l : lines) {
            totalDebit = totalDebit.add(l.debitTry().setScale(2, RoundingMode.HALF_UP));
            totalCredit = totalCredit.add(l.creditTry().setScale(2, RoundingMode.HALF_UP));
        }
        if (totalDebit.compareTo(BigDecimal.ZERO) <= 0 || totalDebit.compareTo(totalCredit) != 0) {
            throw new IllegalArgumentException(
                    "Unbalanced ledger posting: debit=" + totalDebit + ", credit=" + totalCredit);
        }

        // Idempotent guard on (reference_type, reference_id)
        UUID existingId = jdbc.sql("""
                SELECT id FROM ledger_entries
                 WHERE reference_type = :refType AND reference_id = :refId
                """)
                .param("refType", referenceType)
                .param("refId", referenceId)
                .query(UUID.class)
                .optional()
                .orElse(null);
        if (existingId != null) {
            return existingId;
        }

        Map<String, UUID> accountIds = loadAccountIds();
        UUID entryId = UUID.randomUUID();
        Instant now = clock.instant();

        jdbc.sql("""
                INSERT INTO ledger_entries (id, reference_type, reference_id, description, created_at)
                VALUES (:id, :refType, :refId, :desc, :now)
                """)
                .param("id", entryId)
                .param("refType", referenceType)
                .param("refId", referenceId)
                .param("desc", description)
                .param("now", Timestamp.from(now))
                .update();

        for (PostingLine l : lines) {
            UUID accountId = accountIds.get(l.account().name());
            if (accountId == null) {
                throw new IllegalStateException("Missing seeded ledger account: " + l.account());
            }
            jdbc.sql("""
                    INSERT INTO ledger_lines (id, entry_id, account_id, debit_try, credit_try)
                    VALUES (:id, :entryId, :accountId, :debit, :credit)
                    """)
                    .param("id", UUID.randomUUID())
                    .param("entryId", entryId)
                    .param("accountId", accountId)
                    .param("debit", l.debitTry().setScale(2, RoundingMode.HALF_UP))
                    .param("credit", l.creditTry().setScale(2, RoundingMode.HALF_UP))
                    .update();
        }
        return entryId;
    }

    public TrialBalanceResponse getTrialBalance() {
        List<AccountBalance> rows = jdbc.sql("""
                SELECT a.code,
                       a.name,
                       a.account_type,
                       COALESCE(SUM(l.debit_try), 0.00)  AS total_debit,
                       COALESCE(SUM(l.credit_try), 0.00) AS total_credit
                  FROM ledger_accounts a
                  LEFT JOIN ledger_lines l ON l.account_id = a.id
                 GROUP BY a.id, a.code, a.name, a.account_type
                 ORDER BY a.code
                """)
                .query((rs, rowNum) -> {
                    BigDecimal d = rs.getBigDecimal("total_debit").setScale(2, RoundingMode.HALF_UP);
                    BigDecimal c = rs.getBigDecimal("total_credit").setScale(2, RoundingMode.HALF_UP);
                    String type = rs.getString("account_type");
                    BigDecimal net = ("ASSET".equals(type) || "EXPENSE".equals(type))
                            ? d.subtract(c)
                            : c.subtract(d);
                    return new AccountBalance(
                            rs.getString("code"),
                            rs.getString("name"),
                            type,
                            d,
                            c,
                            net.setScale(2, RoundingMode.HALF_UP));
                })
                .list();

        BigDecimal sumDebit = rows.stream()
                .map(AccountBalance::totalDebitTry)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal sumCredit = rows.stream()
                .map(AccountBalance::totalCreditTry)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
        return new TrialBalanceResponse(sumDebit, sumCredit, sumDebit.compareTo(sumCredit) == 0, rows);
    }

    private Map<String, UUID> loadAccountIds() {
        return jdbc.sql("SELECT code, id FROM ledger_accounts")
                .query((rs, rowNum) -> Map.entry(rs.getString("code"), rs.getObject("id", UUID.class)))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }
}
