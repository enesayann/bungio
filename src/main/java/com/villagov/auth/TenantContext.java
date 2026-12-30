package com.villagov.auth;

import com.villagov.common.ApiException;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;

/**
 * Thread-bound authentication and tenant isolation context.
 * Cleared unconditionally by AuthFilter after every HTTP request, and scoped temporarily
 * via withTenant(...) during public guest booking or background worker operations.
 */
public final class TenantContext {

    private static final ThreadLocal<AuthPrincipal> PRINCIPAL = new ThreadLocal<>();
    private static final ThreadLocal<UUID> TENANT_OVERRIDE = new ThreadLocal<>();

    private TenantContext() {}

    public static void setPrincipal(AuthPrincipal principal) {
        PRINCIPAL.set(principal);
        TENANT_OVERRIDE.set(principal != null ? principal.tenantId() : null);
    }

    public static AuthPrincipal currentPrincipalOrNull() {
        return PRINCIPAL.get();
    }

    public static AuthPrincipal requirePrincipal() {
        AuthPrincipal p = PRINCIPAL.get();
        if (p == null) {
            throw new ApiException(
                    HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED", "Valid Bearer token is required.");
        }
        return p;
    }

    public static UUID requireTenantId() {
        UUID override = TENANT_OVERRIDE.get();
        if (override != null) {
            return override;
        }
        return requirePrincipal().tenantId();
    }

    public static <T> T withTenant(UUID tenantId, Supplier<T> action) {
        UUID prev = TENANT_OVERRIDE.get();
        TENANT_OVERRIDE.set(tenantId);
        try {
            return action.get();
        } finally {
            if (prev != null) {
                TENANT_OVERRIDE.set(prev);
            } else {
                AuthPrincipal p = PRINCIPAL.get();
                if (p != null) {
                    TENANT_OVERRIDE.set(p.tenantId());
                } else {
                    TENANT_OVERRIDE.remove();
                }
            }
        }
    }

    public static void clear() {
        PRINCIPAL.remove();
        TENANT_OVERRIDE.remove();
    }
}
