package com.villagov.block;

import com.villagov.auth.TenantContext;
import com.villagov.block.BlockDtos.BlockResponse;
import com.villagov.block.BlockDtos.CreateBlockRequest;
import com.villagov.common.ApiException;
import com.villagov.common.GlobalExceptionHandler;
import com.villagov.property.AvailabilityCacheService;
import com.villagov.property.PropertyRepository;
import com.villagov.reservation.ReservationRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class BlockService {

    private final BlockRepository blockRepository;
    private final PropertyRepository propertyRepository;
    private final ReservationRepository reservationRepository;
    private final AvailabilityCacheService availabilityCache;
    private final TransactionTemplate txTemplate;
    private final Clock clock;

    public BlockService(
            BlockRepository blockRepository,
            PropertyRepository propertyRepository,
            ReservationRepository reservationRepository,
            AvailabilityCacheService availabilityCache,
            TransactionTemplate txTemplate,
            Clock clock) {
        this.blockRepository = blockRepository;
        this.propertyRepository = propertyRepository;
        this.reservationRepository = reservationRepository;
        this.availabilityCache = availabilityCache;
        this.txTemplate = txTemplate;
        this.clock = clock;
    }

    public List<BlockResponse> list(UUID propertyId, LocalDate from, LocalDate to) {
        return blockRepository.listForTenant(TenantContext.requireTenantId(), propertyId, from, to);
    }

    public BlockResponse createManualBlock(CreateBlockRequest req) {
        UUID tenantId = TenantContext.requireTenantId();
        long nights = ChronoUnit.DAYS.between(req.startDate(), req.endDate());
        if (nights < 1 || nights > 365) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_DATE_RANGE",
                    "Block period must span between 1 and 365 nights.");
        }

        String reason = (req.reason() == null || req.reason().isBlank())
                ? "Bakim / Kisisel Kullanim"
                : req.reason().trim();

        try {
            BlockResponse created = txTemplate.execute(status -> {
                propertyRepository.findById(tenantId, req.propertyId())
                        .orElseThrow(() -> new ApiException(
                                HttpStatus.NOT_FOUND, "PROPERTY_NOT_FOUND", "Property not found: " + req.propertyId()));
                reservationRepository.lockPropertyForBooking(req.propertyId());

                if (blockRepository.hasActiveReservationOverlap(
                        tenantId, req.propertyId(), req.startDate(), req.endDate())) {
                    throw new ApiException(
                            HttpStatus.CONFLICT,
                            "DATE_RANGE_UNAVAILABLE",
                            "Selected dates overlap an active reservation.");
                }
                return blockRepository.insert(
                        UUID.randomUUID(),
                        tenantId,
                        req.propertyId(),
                        req.startDate(),
                        req.endDate(),
                        reason,
                        "MANUAL",
                        null,
                        null,
                        clock.instant());
            });
            availabilityCache.evictProperty(req.propertyId());
            return created;
        } catch (DataAccessException ex) {
            if ("23P01".equals(GlobalExceptionHandler.extractSqlState(ex))) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "DATE_RANGE_UNAVAILABLE",
                        "Selected dates overlap an existing block.");
            }
            throw ex;
        }
    }

    public void deleteBlock(UUID blockId) {
        UUID tenantId = TenantContext.requireTenantId();
        UUID propertyId = txTemplate.execute(status -> {
            BlockResponse existing = blockRepository.findById(tenantId, blockId)
                    .orElseThrow(() -> new ApiException(
                            HttpStatus.NOT_FOUND, "BLOCK_NOT_FOUND", "Block not found: " + blockId));
            blockRepository.deleteById(tenantId, blockId);
            return existing.propertyId();
        });
        availabilityCache.evictProperty(propertyId);
    }
}
