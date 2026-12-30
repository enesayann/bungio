package com.villagov.outbox;

import com.villagov.outbox.OutboxService.ClaimedEvent;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class OutboxDispatcher {

    private static final Logger log = LoggerFactory.getLogger(OutboxDispatcher.class);

    private final OutboxService outboxService;
    private final WebhookSimulatorClient webhookClient;
    private final boolean workersEnabled;
    private final long leaseSeconds;
    private final int maxAttempts;

    public OutboxDispatcher(
            OutboxService outboxService,
            WebhookSimulatorClient webhookClient,
            @Value("${villagov.workers.enabled:true}") boolean workersEnabled,
            @Value("${villagov.outbox.lease-seconds:30}") long leaseSeconds,
            @Value("${villagov.outbox.max-attempts:5}") int maxAttempts) {
        this.outboxService = outboxService;
        this.webhookClient = webhookClient;
        this.workersEnabled = workersEnabled;
        this.leaseSeconds = leaseSeconds;
        this.maxAttempts = maxAttempts;
    }

    @Scheduled(fixedDelayString = "${villagov.workers.outbox-interval-ms:2000}")
    public void scheduledDispatch() {
        if (!workersEnabled) {
            return;
        }
        dispatchOnce(50);
    }

    public int dispatchOnce(int batchSize) {
        List<ClaimedEvent> events = outboxService.claimBatch(batchSize, leaseSeconds);
        int processed = 0;
        for (ClaimedEvent event : events) {
            try {
                webhookClient.deliver(event);
                outboxService.markSent(event.id());
            } catch (Exception ex) {
                long baseBackoff = 1L << Math.min(event.attempts() + 1, 6);
                long jitter = ThreadLocalRandom.current().nextLong(0, Math.max(1, baseBackoff / 2 + 1));
                outboxService.markFailed(
                        event.id(), event.attempts(), maxAttempts, baseBackoff + jitter, ex.getMessage());
                log.debug("Outbox delivery failed for {} (attempt {}): {}", event.id(), event.attempts() + 1, ex.getMessage());
            }
            processed++;
        }
        return processed;
    }
}
