package com.villagov.auth;

import java.util.UUID;

public record AuthPrincipal(
        UUID userId,
        UUID tenantId,
        String email,
        String fullName,
        UserRole role,
        int tokenVersion) {

    public AuthPrincipal(
            UUID userId, UUID tenantId, String email, String fullName, UserRole role) {
        this(userId, tenantId, email, fullName, role, 1);
    }
}
