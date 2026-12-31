package com.villagov.block;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public final class BlockDtos {

    private BlockDtos() {}

    public record CreateBlockRequest(
            @NotNull UUID propertyId,
            @NotNull LocalDate startDate,
            @NotNull LocalDate endDate,
            @Size(max = 160) String reason) {}

    public record BlockResponse(
            UUID id,
            UUID propertyId,
            LocalDate startDate,
            LocalDate endDate,
            String reason,
            String source,
            UUID feedId,
            String externalUid,
            Instant createdAt) {}
}
