package com.villagov.outbox;

import com.villagov.outbox.OutboxService.ClaimedEvent;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Deterministic in-process webhook/notification receiver for outbox delivery testing.
 * Computes and validates HMAC-SHA256 signatures and supports fault injection for retry/DLQ tests.
 */
@Component
public class WebhookSimulatorClient {

    public record DeliveredWebhook(String eventId, String eventType, String payload, String signature) {}

    private final String hmacSecret;
    private final AtomicBoolean forceFail = new AtomicBoolean(false);
    private final CopyOnWriteArrayList<DeliveredWebhook> delivered = new CopyOnWriteArrayList<>();

    public WebhookSimulatorClient(
            @Value("${villagov.outbox.hmac-secret:villagov-local-dev-hmac-secret}") String hmacSecret) {
        this.hmacSecret = hmacSecret;
    }

    public void deliver(ClaimedEvent event) {
        String signature = sign(event.id().toString() + "." + event.payloadJson());
        if (forceFail.get()) {
            throw new RuntimeException("Simulated downstream webhook 503 Service Unavailable");
        }
        delivered.add(new DeliveredWebhook(event.id().toString(), event.eventType(), event.payloadJson(), signature));
    }

    public String sign(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(hmacSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC signing failed", e);
        }
    }

    public void setForceFail(boolean fail) {
        forceFail.set(fail);
    }

    public List<DeliveredWebhook> getDelivered() {
        return List.copyOf(delivered);
    }

    public void clear() {
        delivered.clear();
        forceFail.set(false);
    }
}
