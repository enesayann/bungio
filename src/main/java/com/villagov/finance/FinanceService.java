package com.villagov.finance;

import com.villagov.auth.TenantContext;
import com.villagov.business.BusinessService;
import com.villagov.common.ApiException;
import com.villagov.finance.FinanceDtos.CreateExpenseRequest;
import com.villagov.finance.FinanceDtos.ExpenseResponse;
import com.villagov.finance.FinanceDtos.FinanceSummaryResponse;
import com.villagov.finance.FinanceDtos.PropertyFinanceBreakdown;
import com.villagov.property.PropertyDtos.PropertyResponse;
import com.villagov.property.PropertyRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FinanceService {

    private static final Set<String> VALID_CATEGORIES =
            Set.of("CLEANING", "UTILITIES", "MAINTENANCE", "SUPPLIES", "OTHER");

    private final JdbcClient jdbc;
    private final BusinessService businessService;
    private final PropertyRepository propertyRepository;
    private final Clock clock;
    private final ZoneId businessZoneId;

    public FinanceService(
            JdbcClient jdbc,
            BusinessService businessService,
            PropertyRepository propertyRepository,
            Clock clock,
            ZoneId businessZoneId) {
        this.jdbc = jdbc;
        this.businessService = businessService;
        this.propertyRepository = propertyRepository;
        this.clock = clock;
        this.businessZoneId = businessZoneId;
    }

    public FinanceSummaryResponse getSummary(String monthParam, UUID businessId) {
        UUID tenantId = TenantContext.requireTenantId();
        YearMonth ym = parseMonth(monthParam);
        if (businessId != null) {
            businessService.requireBelongsToTenant(tenantId, businessId);
        }
        LocalDate monthStart = ym.atDay(1);
        LocalDate monthEnd = ym.plusMonths(1).atDay(1);
        Instant startUtc = monthStart.atStartOfDay(businessZoneId).toInstant();
        Instant endUtc = monthEnd.atStartOfDay(businessZoneId).toInstant();

        List<PropertyResponse> properties = propertyRepository.findAll(tenantId, false, businessId);
        Map<UUID, BigDecimal> collectedByProp = new HashMap<>();
        Map<UUID, BigDecimal> expensesByProp = new HashMap<>();
        Map<UUID, Integer> nightsByProp = new HashMap<>();
        Map<UUID, Integer> bookingsByProp = new HashMap<>();

        // Net payments collected in month (excluding refunds & reversals)
        StringBuilder paySql = new StringBuilder("""
                SELECT r.property_id,
                       pi.method,
                       SUM(CASE WHEN pi.kind IN ('REFUND', 'REVERSAL') THEN -pi.amount_try ELSE pi.amount_try END) AS net_amount
                  FROM payment_intents pi
                  JOIN reservations r ON r.id = pi.reservation_id
                  JOIN properties p ON p.id = r.property_id
                 WHERE pi.tenant_id = :tid
                   AND pi.status = 'SUCCEEDED'
                   AND pi.settled_at >= :startUtc
                   AND pi.settled_at < :endUtc
                """);
        if (businessId != null) {
            paySql.append(" AND p.business_id = :bid");
        }
        paySql.append(" GROUP BY r.property_id, pi.method");

        var paySpec = jdbc.sql(paySql.toString())
                .param("tid", tenantId)
                .param("startUtc", Timestamp.from(startUtc))
                .param("endUtc", Timestamp.from(endUtc));
        if (businessId != null) {
            paySpec = paySpec.param("bid", businessId);
        }

        BigDecimal[] bankCash = {BigDecimal.ZERO, BigDecimal.ZERO};
        paySpec.query((rs, rowNum) -> {
            UUID pid = rs.getObject("property_id", UUID.class);
            String method = rs.getString("method");
            BigDecimal net = rs.getBigDecimal("net_amount").setScale(2, RoundingMode.HALF_UP);
            collectedByProp.merge(pid, net, BigDecimal::add);
            if ("CASH".equals(method)) {
                bankCash[1] = bankCash[1].add(net);
            } else {
                bankCash[0] = bankCash[0].add(net);
            }
            return null;
        }).list();

        // Confirmed/paid bookings & occupied nights overlapping month
        StringBuilder staySql = new StringBuilder("""
                SELECT r.property_id,
                       lower(r.stay_period) AS check_in,
                       upper(r.stay_period) AS check_out
                  FROM reservations r
                  JOIN properties p ON p.id = r.property_id
                 WHERE r.tenant_id = :tid
                   AND r.status IN ('CONFIRMED', 'PAID_IN_FULL')
                   AND r.stay_period && daterange(:mStart, :mEnd, '[)')
                """);
        if (businessId != null) {
            staySql.append(" AND p.business_id = :bid");
        }
        var staySpec = jdbc.sql(staySql.toString())
                .param("tid", tenantId)
                .param("mStart", Date.valueOf(monthStart))
                .param("mEnd", Date.valueOf(monthEnd));
        if (businessId != null) {
            staySpec = staySpec.param("bid", businessId);
        }

        int totalBookings = 0;
        int totalNights = 0;
        for (var row : staySpec.query((rs, rowNum) -> new Object[] {
            rs.getObject("property_id", UUID.class),
            rs.getDate("check_in").toLocalDate(),
            rs.getDate("check_out").toLocalDate()
        }).list()) {
            UUID pid = (UUID) row[0];
            LocalDate in = (LocalDate) row[1];
            LocalDate out = (LocalDate) row[2];
            LocalDate clippedStart = in.isBefore(monthStart) ? monthStart : in;
            LocalDate clippedEnd = out.isAfter(monthEnd) ? monthEnd : out;
            int nights = (int) Math.max(0L, ChronoUnit.DAYS.between(clippedStart, clippedEnd));
            nightsByProp.merge(pid, nights, Integer::sum);
            bookingsByProp.merge(pid, 1, Integer::sum);
            totalBookings++;
            totalNights += nights;
        }

        List<ExpenseResponse> expenses = listExpenses(tenantId, monthStart, monthEnd, businessId);
        BigDecimal totalExpenses = BigDecimal.ZERO;
        for (ExpenseResponse exp : expenses) {
            totalExpenses = totalExpenses.add(exp.amountTry());
            if (exp.propertyId() != null) {
                expensesByProp.merge(exp.propertyId(), exp.amountTry(), BigDecimal::add);
            }
        }

        BigDecimal bank = bankCash[0].setScale(2, RoundingMode.HALF_UP);
        BigDecimal cash = bankCash[1].setScale(2, RoundingMode.HALF_UP);
        BigDecimal totalCollected = bank.add(cash).setScale(2, RoundingMode.HALF_UP);
        totalExpenses = totalExpenses.setScale(2, RoundingMode.HALF_UP);
        BigDecimal netCashflow = totalCollected.subtract(totalExpenses).setScale(2, RoundingMode.HALF_UP);

        int activeCount = (int) properties.stream().filter(PropertyResponse::active).count();
        int availableNights = activeCount * ym.lengthOfMonth();
        double occupancyPct = availableNights > 0
                ? Math.round((totalNights * 1000.0) / availableNights) / 10.0
                : 0.0;

        List<PropertyFinanceBreakdown> byProperty = new ArrayList<>();
        for (PropertyResponse p : properties) {
            int bookings = bookingsByProp.getOrDefault(p.id(), 0);
            int nights = nightsByProp.getOrDefault(p.id(), 0);
            BigDecimal col = collectedByProp.getOrDefault(p.id(), BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
            BigDecimal exp = expensesByProp.getOrDefault(p.id(), BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
            if (!p.active() && bookings == 0 && col.compareTo(BigDecimal.ZERO) == 0 && exp.compareTo(BigDecimal.ZERO) == 0) {
                continue;
            }
            byProperty.add(new PropertyFinanceBreakdown(p.id(), p.name(), bookings, nights, col, exp));
        }

        return new FinanceSummaryResponse(
                ym.toString(),
                businessId,
                totalCollected,
                bank,
                cash,
                totalExpenses,
                netCashflow,
                totalBookings,
                totalNights,
                availableNights,
                occupancyPct,
                byProperty,
                expenses);
    }

    @Transactional
    public ExpenseResponse createExpense(CreateExpenseRequest req) {
        UUID tenantId = TenantContext.requireTenantId();
        String category = req.category().trim().toUpperCase();
        if (!VALID_CATEGORIES.contains(category)) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_EXPENSE",
                    "Expense category must be one of: CLEANING, UTILITIES, MAINTENANCE, SUPPLIES, OTHER.");
        }

        UUID businessId = req.businessId();
        String propName = null;
        if (req.propertyId() != null) {
            PropertyResponse prop = propertyRepository.findById(tenantId, req.propertyId())
                    .orElseThrow(() -> new ApiException(
                            HttpStatus.NOT_FOUND, "PROPERTY_NOT_FOUND", "Property not found."));
            businessId = prop.businessId();
            propName = prop.name();
        } else {
            businessId = businessService.resolveBusinessIdForNewProperty(tenantId, businessId);
        }

        UUID id = UUID.randomUUID();
        BigDecimal amount = req.amountTry().setScale(2, RoundingMode.HALF_UP);
        Instant now = clock.instant();
        String desc = req.description().trim();

        jdbc.sql("""
                INSERT INTO expenses (
                    id, tenant_id, business_id, property_id, expense_date, category, amount_try, description, created_at
                ) VALUES (
                    :id, :tid, :bid, :pid, :date, :cat, :amount, :desc, :now
                )
                """)
                .param("id", id)
                .param("tid", tenantId)
                .param("bid", businessId)
                .param("pid", req.propertyId())
                .param("date", Date.valueOf(req.expenseDate()))
                .param("cat", category)
                .param("amount", amount)
                .param("desc", desc)
                .param("now", Timestamp.from(now))
                .update();

        return new ExpenseResponse(id, businessId, req.propertyId(), propName, req.expenseDate(), category, amount, desc, now);
    }

    @Transactional
    public void deleteExpense(UUID expenseId) {
        UUID tenantId = TenantContext.requireTenantId();
        int deleted = jdbc.sql("DELETE FROM expenses WHERE id = :id AND tenant_id = :tid")
                .param("id", expenseId)
                .param("tid", tenantId)
                .update();
        if (deleted == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "EXPENSE_NOT_FOUND", "Expense not found.");
        }
    }

    public String exportCsv(String monthParam, UUID businessId) {
        UUID tenantId = TenantContext.requireTenantId();
        YearMonth ym = parseMonth(monthParam);
        if (businessId != null) {
            businessService.requireBelongsToTenant(tenantId, businessId);
        }
        LocalDate monthStart = ym.atDay(1);
        LocalDate monthEnd = ym.plusMonths(1).atDay(1);

        StringBuilder sb = new StringBuilder();
        sb.append('\uFEFF'); // UTF-8 BOM for Microsoft Excel Turkish character compatibility
        sb.append("Tip,Tarih,Tesis,Misafir/Aciklama,Durum/Kategori,Toplam/Tutar (TRY),Odenen (TRY)\r\n");

        StringBuilder resSql = new StringBuilder("""
                SELECT lower(r.stay_period) AS check_in,
                       upper(r.stay_period) AS check_out,
                       p.name AS property_name,
                       r.guest_name,
                       r.status,
                       r.total_amount_try,
                       COALESCE((
                           SELECT SUM(CASE WHEN pi.kind IN ('REFUND', 'REVERSAL') THEN -pi.amount_try ELSE pi.amount_try END)
                             FROM payment_intents pi
                            WHERE pi.reservation_id = r.id
                              AND pi.status = 'SUCCEEDED'
                       ), 0.00) AS paid_try
                  FROM reservations r
                  JOIN properties p ON p.id = r.property_id
                 WHERE r.tenant_id = :tid
                   AND r.stay_period && daterange(:mStart, :mEnd, '[)')
                """);
        if (businessId != null) {
            resSql.append(" AND p.business_id = :bid");
        }
        resSql.append(" ORDER BY lower(r.stay_period) ASC");

        var resSpec = jdbc.sql(resSql.toString())
                .param("tid", tenantId)
                .param("mStart", Date.valueOf(monthStart))
                .param("mEnd", Date.valueOf(monthEnd));
        if (businessId != null) {
            resSpec = resSpec.param("bid", businessId);
        }

        resSpec.query((rs, rowNum) -> {
            sb.append(csvCell("REZERVASYON")).append(',')
                    .append(csvCell(rs.getDate("check_in").toLocalDate() + " / " + rs.getDate("check_out").toLocalDate())).append(',')
                    .append(csvCell(rs.getString("property_name"))).append(',')
                    .append(csvCell(rs.getString("guest_name"))).append(',')
                    .append(csvCell(rs.getString("status"))).append(',')
                    .append(csvCell(rs.getBigDecimal("total_amount_try").setScale(2, RoundingMode.HALF_UP).toPlainString())).append(',')
                    .append(csvCell(rs.getBigDecimal("paid_try").setScale(2, RoundingMode.HALF_UP).toPlainString()))
                    .append("\r\n");
            return null;
        }).list();

        for (ExpenseResponse exp : listExpenses(tenantId, monthStart, monthEnd, businessId)) {
            sb.append(csvCell("GIDER")).append(',')
                    .append(csvCell(exp.expenseDate().toString())).append(',')
                    .append(csvCell(exp.propertyName() != null ? exp.propertyName() : "Genel")).append(',')
                    .append(csvCell(exp.description())).append(',')
                    .append(csvCell(exp.category())).append(',')
                    .append(csvCell("-" + exp.amountTry().toPlainString())).append(',')
                    .append(csvCell(""))
                    .append("\r\n");
        }

        return sb.toString();
    }

    private List<ExpenseResponse> listExpenses(UUID tenantId, LocalDate from, LocalDate to, UUID businessId) {
        StringBuilder sql = new StringBuilder("""
                SELECT e.id, e.business_id, e.property_id, p.name AS property_name,
                       e.expense_date, e.category, e.amount_try, e.description, e.created_at
                  FROM expenses e
                  LEFT JOIN properties p ON p.id = e.property_id
                 WHERE e.tenant_id = :tid
                   AND e.expense_date >= :fromDate
                   AND e.expense_date < :toDate
                """);
        if (businessId != null) {
            sql.append(" AND e.business_id = :bid");
        }
        sql.append(" ORDER BY e.expense_date DESC, e.created_at DESC");

        var spec = jdbc.sql(sql.toString())
                .param("tid", tenantId)
                .param("fromDate", Date.valueOf(from))
                .param("toDate", Date.valueOf(to));
        if (businessId != null) {
            spec = spec.param("bid", businessId);
        }
        return spec.query((rs, rowNum) -> new ExpenseResponse(
                rs.getObject("id", UUID.class),
                rs.getObject("business_id", UUID.class),
                rs.getObject("property_id", UUID.class),
                rs.getString("property_name"),
                rs.getDate("expense_date").toLocalDate(),
                rs.getString("category"),
                rs.getBigDecimal("amount_try").setScale(2, RoundingMode.HALF_UP),
                rs.getString("description"),
                rs.getTimestamp("created_at").toInstant())).list();
    }

    private YearMonth parseMonth(String raw) {
        if (raw == null || raw.isBlank()) {
            return YearMonth.from(LocalDate.ofInstant(clock.instant(), businessZoneId));
        }
        try {
            return YearMonth.parse(raw.trim());
        } catch (Exception ex) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_MONTH", "Month must be formatted as YYYY-MM.");
        }
    }

    /**
     * Neutralizes spreadsheet formula injection (=, +, -, @, tab, CR) and quotes RFC 4180 CSV cells.
     * Note: leading '-' is allowed strictly on pure numeric literals (e.g. "-250.00").
     */
    static String csvCell(String raw) {
        String val = raw == null ? "" : raw;
        if (!val.isEmpty()) {
            char first = val.charAt(0);
            boolean numericNegative = first == '-' && val.matches("-\\d+(\\.\\d+)?");
            if (!numericNegative
                    && (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r')) {
                val = "'" + val;
            }
        }
        if (val.contains(",") || val.contains("\"") || val.contains("\n") || val.contains("\r")) {
            return "\"" + val.replace("\"", "\"\"") + "\"";
        }
        return val;
    }
}
