package com.villagov.auth;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class AuthDtos {

    private AuthDtos() {}

    public record RegisterOperatorRequest(
            @NotBlank @Size(max = 160) String businessName,
            @NotBlank @Size(max = 160) String fullName,
            @NotBlank @Email @Size(max = 255) String email,
            @NotBlank @Size(min = 8, max = 100) String password,
            @Size(max = 32) String whatsappPhone,
            @Size(max = 120) String ibanInfo,
            @Size(max = 160) String accountHolder) {}

    public record LoginRequest(
            @NotBlank @Size(max = 255) String email,
            @NotBlank String password) {}

    public record ChangePasswordRequest(
            @NotBlank String currentPassword,
            @NotBlank @Size(min = 8, max = 100) String newPassword) {}

    public record UpdateTenantRequest(
            @Size(min = 1, max = 160) String name,
            @Size(max = 32) String whatsappPhone,
            @Size(max = 120) String ibanInfo,
            @Size(max = 160) String accountHolder) {}

    public record CreateOrAssignOwnerRequest(
            @NotBlank @Size(max = 160) String fullName,
            @NotBlank @Email @Size(max = 255) String email,
            @Size(min = 8, max = 100) String temporaryPassword,
            @NotEmpty List<UUID> propertyIds) {}

    public record TenantProfile(
            UUID id,
            String name,
            String slug,
            String whatsappPhone,
            String ibanInfo,
            String accountHolder,
            Instant createdAt) {}

    public record UserProfile(
            UUID id,
            UUID tenantId,
            String email,
            String fullName,
            UserRole role) {}

    public record AuthResponse(
            String accessToken,
            Instant expiresAt,
            String refreshToken,
            UserProfile user,
            TenantProfile tenant) {

        public AuthResponse(
                String accessToken,
                Instant expiresAt,
                UserProfile user,
                TenantProfile tenant) {
            this(accessToken, expiresAt, null, user, tenant);
        }
    }

    public record RefreshTokenRequest(
            @NotBlank @Size(max = 256) String refreshToken) {}

    public record GoogleLoginRequest(
            @NotBlank @Size(max = 4096) String idToken,
            @Size(max = 160) String businessName,
            @Size(max = 32) String whatsappPhone) {}

    public record GoogleLoginResponse(
            boolean needsBusinessSetup,
            String email,
            String fullName,
            AuthResponse auth) {}

    public record MeResponse(
            UserProfile user,
            TenantProfile tenant) {}

    public record OwnerSummary(
            UUID ownerId,
            String fullName,
            String email,
            boolean active,
            List<UUID> assignedPropertyIds) {}
}
