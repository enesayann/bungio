package com.villagov.auth;

import java.util.UUID;

public record AuthPrincipal(
        UUID userId,
        UUID tenantId,
        String email,
        String fullName,
        UserRole role) {}
