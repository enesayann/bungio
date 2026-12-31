package com.villagov.auth;

import com.villagov.auth.AuthDtos.AuthResponse;
import com.villagov.auth.AuthDtos.ChangePasswordRequest;
import com.villagov.auth.AuthDtos.CreateOrAssignOwnerRequest;
import com.villagov.auth.AuthDtos.GoogleLoginRequest;
import com.villagov.auth.AuthDtos.GoogleLoginResponse;
import com.villagov.auth.AuthDtos.LoginRequest;
import com.villagov.auth.AuthDtos.MeResponse;
import com.villagov.auth.AuthDtos.OwnerSummary;
import com.villagov.auth.AuthDtos.RefreshTokenRequest;
import com.villagov.auth.AuthDtos.RegisterOperatorRequest;
import com.villagov.auth.AuthDtos.TenantProfile;
import com.villagov.auth.AuthDtos.UpdateTenantRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/auth/register")
    public ResponseEntity<AuthResponse> register(@Valid @RequestBody RegisterOperatorRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(authService.registerOperator(request));
    }

    @PostMapping("/auth/login")
    public AuthResponse login(@Valid @RequestBody LoginRequest request) {
        return authService.login(request);
    }

    @PostMapping("/auth/google")
    public GoogleLoginResponse googleLogin(@Valid @RequestBody GoogleLoginRequest request) {
        return authService.googleLogin(request);
    }

    @PostMapping("/auth/refresh")
    public AuthResponse refresh(@Valid @RequestBody RefreshTokenRequest request) {
        return authService.refresh(request.refreshToken());
    }

    @PostMapping("/auth/logout")
    public Map<String, String> logout(@RequestBody(required = false) RefreshTokenRequest request) {
        authService.logout(request != null ? request.refreshToken() : null);
        return Map.of("status", "LOGGED_OUT");
    }

    @GetMapping("/auth/me")
    public MeResponse me() {
        return authService.me();
    }

    @PostMapping("/auth/change-password")
    public Map<String, String> changePassword(@Valid @RequestBody ChangePasswordRequest request) {
        authService.changePassword(request);
        return Map.of("status", "PASSWORD_UPDATED");
    }

    @GetMapping("/tenant")
    public TenantProfile getTenant() {
        return authService.getCurrentTenant();
    }

    @PatchMapping("/tenant")
    public TenantProfile updateTenant(@Valid @RequestBody UpdateTenantRequest request) {
        return authService.updateCurrentTenant(request);
    }

    @GetMapping("/owners")
    public List<OwnerSummary> listOwners() {
        return authService.listOwners();
    }

    @PostMapping("/owners")
    public ResponseEntity<OwnerSummary> createOrAssignOwner(
            @Valid @RequestBody CreateOrAssignOwnerRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(authService.createOrAssignOwner(request));
    }

    @DeleteMapping("/owners/{ownerId}/properties/{propertyId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revokeOwnerAccess(@PathVariable UUID ownerId, @PathVariable UUID propertyId) {
        authService.revokeOwnerPropertyAccess(ownerId, propertyId);
    }
}
