package com.villagov.ical;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;

public final class IcalDtos {

    private IcalDtos() {}

    public record CreateIcalFeedRequest(
            @NotBlank @Size(max = 80) String name,
            @NotBlank @Size(max = 1000) String feedUrl) {}

    public record IcalFeedResponse(
            UUID id,
            UUID propertyId,
            String name,
            String feedUrl,
            Instant lastSyncedAt,
            String lastStatus,
            String lastError,
            int importedCount,
            int skippedConflicts,
            Instant createdAt) {

        public IcalFeedResponse(
                UUID id,
                UUID propertyId,
                String name,
                String feedUrl,
                Instant lastSyncedAt,
                String lastStatus,
                String lastError,
                int importedCount,
                Instant createdAt) {
            this(id, propertyId, name, feedUrl, lastSyncedAt, lastStatus, lastError, importedCount, 0, createdAt);
        }
    }

    public record IcalSyncResultResponse(
            IcalFeedResponse feed,
            int importedCount,
            int skippedConflicts) {}
}
