package com.villagov.ledger;

import com.villagov.auth.TenantContext;
import com.villagov.ledger.LedgerDtos.AccountBalance;
import com.villagov.ledger.LedgerDtos.JournalEntryResponse;
import com.villagov.ledger.LedgerDtos.JournalLineView;
import com.villagov.ledger.LedgerDtos.PostingLine;
import com.villagov.ledger.LedgerDtos.TrialBalanceResponse;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Append-only double-entry ledger service isolated per tenant.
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
        validateBalancedLines(lines);
        return postEntry(TenantContext.requireTenantId(), referenceType, referenceId, description, lines);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public UUID postEntry(
            UUID tenantId, String referenceType, UUID referenceId, String description, List<PostingLine> lines) {
        return postEntry(tenantId, referenceType, referenceId, null, description, lines);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public UUID postEntry(
            UUID tenantId,
            String referenceType,
            UUID referenceId,
            UUID reservationId,
            String description,
            List<PostingLine> lines) {
        validateBalancedLines(lines);

        UUID existingId = jdbc.sql("""
                SELECT id FROM ledger_entries
                 WHERE tenant_id = :tenantId AND reference_type = :refType AND reference_id = :refId
                """)
                .param("tenantId", tenantId)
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

        if (reservationId == null) {
            jdbc.sql("""
                    INSERT INTO ledger_entries (id, tenant_id, reference_type, reference_id, description, created_at)
                    VALUES (:id, :tenantId, :refType, :refId, :desc, :now)
                    """)
                    .param("id", entryId)
                    .param("tenantId", tenantId)
                    .param("refType", referenceType)
                    .param("refId", referenceId)
                    .param("desc", description)
                    .param("now", Timestamp.from(now))
                    .update();
        } else {
            jdbc.sql("""
                    INSERT INTO ledger_entries (id, tenant_id, reference_type, reference_id, reservation_id, description, created_at)
                    VALUES (:id, :tenantId, :refType, :refId, :reservationId, :desc, :now)
                    """)
                    .param("id", entryId)
                    .param("tenantId", tenantId)
                    .param("refType", referenceType)
                    .param("refId", referenceId)
                    .param("reservationId", reservationId)
                    .param("desc", description)
                    .param("now", Timestamp.from(now))
                    .update();
        }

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

    private void validateBalancedLines(List<PostingLine> lines) {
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
    }

    public boolean hasRevenueRecognized(UUID tenantId, UUID reservationId) {
        Integer net = jdbc.sql("""
                SELECT (
                    SELECT COUNT(*)
                      FROM ledger_entries le
                     WHERE le.tenant_id = :tenantId
                       AND le.reference_type = 'REVENUE_RECOGNITION'
                       AND (
                           le.reservation_id = :resId
                           OR le.reference_id = :resId
                           OR le.reference_id IN (
                               SELECT pi.id FROM payment_intents pi
                                WHERE pi.tenant_id = :tenantId AND pi.reservation_id = :resId
                           )
                       )
                ) + (
                    SELECT COUNT(*)
                      FROM payment_intents pi
                      JOIN ledger_entries le
                        ON le.tenant_id = pi.tenant_id
                       AND le.reference_type = 'REMAINDER_PAYMENT'
                       AND le.reference_id = pi.id
                     WHERE pi.tenant_id = :tenantId
                       AND pi.reservation_id = :resId
                ) - (
                    SELECT COUNT(*)
                      FROM ledger_entries le
                     WHERE le.tenant_id = :tenantId
                       AND le.reference_type = 'REVENUE_REVERSAL'
                       AND (
                           le.reservation_id = :resId
                           OR le.reference_id = :resId
                           OR le.reference_id IN (
                               SELECT pi.id FROM payment_intents pi
                                WHERE pi.tenant_id = :tenantId AND pi.reservation_id = :resId
                           )
                       )
                )
                """)
                .param("tenantId", tenantId)
                .param("resId", reservationId)
                .query(Integer.class)
                .single();
        return net != null && net > 0;
    }

    public boolean hasRevenueRecognitionRef(UUID tenantId, UUID referenceId) {
        Integer cnt = jdbc.sql("""
                SELECT COUNT(*)
                  FROM ledger_entries
                 WHERE tenant_id = :tenantId
                   AND reference_type = 'REVENUE_RECOGNITION'
                   AND reference_id = :refId
                """)
                .param("tenantId", tenantId)
                .param("refId", referenceId)
                .query(Integer.class)
                .single();
        return cnt != null && cnt > 0;
    }

    public TrialBalanceResponse getTrialBalance() {
        UUID tenantId = TenantContext.requireTenantId();
        List<AccountBalance> rows = jdbc.sql("""
                SELECT a.code,
                       a.name,
                       a.account_type,
                       COALESCE(SUM(tl.debit_try), 0.00)  AS total_debit,
                       COALESCE(SUM(tl.credit_try), 0.00) AS total_credit
                  FROM ledger_accounts a
                  LEFT JOIN (
                      SELECT l.account_id, l.debit_try, l.credit_try
                        FROM ledger_lines l
                        JOIN ledger_entries e ON e.id = l.entry_id
                       WHERE e.tenant_id = :tenantId
                  ) tl ON tl.account_id = a.id
                 GROUP BY a.id, a.code, a.name, a.account_type
                 ORDER BY a.code
                """)
                .param("tenantId", tenantId)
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

    public List<JournalEntryResponse> listRecentEntries(int limit) {
        UUID tenantId = TenantContext.requireTenantId();
        int clamped = Math.max(1, Math.min(limit, 200));
        Map<UUID, JournalEntryResponse> byId = new LinkedHashMap<>();
        jdbc.sql("""
                WITH recent AS (
                    SELECT id, reference_type, reference_id, description, created_at
                      FROM ledger_entries
                     WHERE tenant_id = :tenantId
                     ORDER BY created_at DESC
                     LIMIT :limit
                )
                SELECT r.id AS entry_id,
                       r.reference_type,
                       r.reference_id,
                       r.description,
                       r.created_at,
                       a.code AS account_code,
                       a.name AS account_name,
                       l.debit_try,
                       l.credit_try
                  FROM recent r
                  JOIN ledger_lines l ON l.entry_id = r.id
                  JOIN ledger_accounts a ON a.id = l.account_id
                 ORDER BY r.created_at DESC, r.id, l.debit_try DESC, a.code ASC
                """)
                .param("tenantId", tenantId)
                .param("limit", clamped)
                .query((rs, rowNum) -> {
                    UUID entryId = rs.getObject("entry_id", UUID.class);
                    JournalEntryResponse entry = byId.computeIfAbsent(entryId, k -> {
                        try {
                            return new JournalEntryResponse(
                                    entryId,
                                    rs.getString("reference_type"),
                                    rs.getObject("reference_id", UUID.class),
                                    rs.getString("description"),
                                    rs.getTimestamp("created_at").toInstant(),
                                    new ArrayList<>());
                        } catch (java.sql.SQLException e) {
                            throw new IllegalStateException(e);
                        }
                    });
                    entry.lines().add(new JournalLineView(
                            rs.getString("account_code"),
                            rs.getString("account_name"),
                            rs.getBigDecimal("debit_try").setScale(2, RoundingMode.HALF_UP),
                            rs.getBigDecimal("credit_try").setScale(2, RoundingMode.HALF_UP)));
                    return null;
                })
                .list();
        return List.copyOf(byId.values());
    }

    private Map<String, UUID> loadAccountIds() {
        return jdbc.sql("SELECT code, id FROM ledger_accounts")
                .query((rs, rowNum) -> Map.entry(rs.getString("code"), rs.getObject("id", UUID.class)))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }
}
