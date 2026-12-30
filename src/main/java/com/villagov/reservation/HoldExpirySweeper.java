package com.villagov.reservation;

import com.villagov.idempotency.IdempotencyService;
import com.villagov.outbox.OutboxService;
import com.villagov.property.AvailabilityCacheService;
import com.villagov.reservation.ReservationRepository.ExpiredHoldRow;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class HoldExpirySweeper {

    private final ReservationRepository reservationRepository;
    private final IdempotencyService idempotencyService;
    private final OutboxService outboxService;
    private final AvailabilityCacheService availabilityCache;
    private final TransactionTemplate txTemplate;
    private final Clock clock;
    private final boolean workersEnabled;

    public HoldExpirySweeper(
            ReservationRepository reservationRepository,
            IdempotencyService idempotencyService,
            OutboxService outboxService,
            AvailabilityCacheService availabilityCache,
            TransactionTemplate txTemplate,
            Clock clock,
            @Value("${villagov.workers.enabled:true}") boolean workersEnabled) {
        this.reservationRepository = reservationRepository;
        this.idempotencyService = idempotencyService;
        this.outboxService = outboxService;
        this.availabilityCache = availabilityCache;
        this.txTemplate = txTemplate;
        this.clock = clock;
        this.workersEnabled = workersEnabled;
    }

    @Scheduled(fixedDelayString = "${villagov.workers.hold-expiry-interval-ms:15000}")
    public void scheduledSweep() {
        if (!workersEnabled) {
            return;
        }
        sweepOnce(100);
    }

    public int sweepOnce(int limit) {
        Instant now = clock.instant();
        List<ExpiredHoldRow> expired = txTemplate.execute(status -> {
            List<ExpiredHoldRow> rows = reservationRepository.expireOverdueHolds(now, limit);
            for (ExpiredHoldRow row : rows) {
                outboxService.enqueueForTenant(
                        row.tenantId(),
                        "RESERVATION",
                        row.id(),
                        "RESERVATION_EXPIRED",
                        Map.of(
                                "reservationId", row.id().toString(),
                                "propertyId", row.propertyId().toString()));
            }
            return rows;
        });

        idempotencyService.purgeExpired(now, limit * 5);

        if (expired != null) {
            expired.stream().map(ExpiredHoldRow::propertyId).distinct().forEach(availabilityCache::evictProperty);
            return expired.size();
        }
        return 0;
    }
}
