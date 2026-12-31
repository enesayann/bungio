package com.villagov.finance;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class FinanceDtos {

    private FinanceDtos() {}

    public record CreateExpenseRequest(
            UUID businessId,
            UUID propertyId,
            @NotNull LocalDate expenseDate,
            @NotBlank String category,
            @NotNull @DecimalMin("0.01") @Digits(integer = 10, fraction = 2) BigDecimal amountTry,
            @NotBlank @Size(max = 200) String description) {}

    public record ExpenseResponse(
            UUID id,
            UUID businessId,
            UUID propertyId,
            String propertyName,
            LocalDate expenseDate,
            String category,
            BigDecimal amountTry,
            String description,
            Instant createdAt) {}

    public record PropertyFinanceBreakdown(
            UUID propertyId,
            String propertyName,
            int confirmedBookings,
            int occupiedNights,
            BigDecimal collectedTry,
            BigDecimal expensesTry) {}

    public record FinanceSummaryResponse(
            String month,
            UUID businessId,
            BigDecimal totalCollectedTry,
            BigDecimal bankCollectedTry,
            BigDecimal cashCollectedTry,
            BigDecimal totalExpensesTry,
            BigDecimal netCashflowTry,
            int confirmedBookings,
            int occupiedNights,
            int availableNights,
            double occupancyPercent,
            List<PropertyFinanceBreakdown> byProperty,
            List<ExpenseResponse> expenses) {}
}
