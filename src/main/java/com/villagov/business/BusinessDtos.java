package com.villagov.business;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;

public final class BusinessDtos {

    private BusinessDtos() {}

    public record CreateBusinessRequest(
            @NotBlank @Size(max = 160) String name,
            @Size(max = 32) String whatsappPhone,
            @Size(max = 120) String ibanInfo,
            @Size(max = 160) String accountHolder) {}

    public record UpdateBusinessRequest(
            @Size(min = 1, max = 160) String name,
            @Size(max = 32) String whatsappPhone,
            @Size(max = 120) String ibanInfo,
            @Size(max = 160) String accountHolder) {}

    public record BusinessResponse(
            UUID id,
            String name,
            String whatsappPhone,
            String ibanInfo,
            String accountHolder,
            Instant createdAt) {}
}
