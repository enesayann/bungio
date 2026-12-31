package com.villagov.auth;

import com.villagov.auth.AuthDtos.AuthResponse;
import com.villagov.auth.AuthDtos.ChangePasswordRequest;
import com.villagov.auth.AuthDtos.CreateOrAssignOwnerRequest;
import com.villagov.auth.AuthDtos.GoogleLoginRequest;
import com.villagov.auth.AuthDtos.GoogleLoginResponse;
import com.villagov.auth.AuthDtos.LoginRequest;
import com.villagov.auth.AuthDtos.MeResponse;
import com.villagov.auth.AuthDtos.OwnerSummary;
import com.villagov.auth.AuthDtos.RegisterOperatorRequest;
import com.villagov.auth.AuthDtos.TenantProfile;
import com.villagov.auth.AuthDtos.UpdateTenantRequest;
import com.villagov.auth.AuthDtos.UserProfile;
import com.villagov.auth.GoogleTokenVerifier.VerifiedGoogleUser;
import com.villagov.auth.JwtService.IssuedToken;
import com.villagov.business.BusinessService;
import com.villagov.common.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {

    private record UserRow(
            UUID id,
            UUID tenantId,
            String email,
            String passwordHash,
            String fullName,
            UserRole role,
            boolean active,
            int tokenVersion) {}

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final Base64.Encoder B64_URL_ENC = Base64.getUrlEncoder().withoutPadding();

    private final JdbcClient jdbc;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final TokenStateService tokenStateService;
    private final BusinessService businessService;
    private final GoogleTokenVerifier googleTokenVerifier;
    private final Clock clock;
    private final long refreshTtlDays;

    public AuthService(
            JdbcClient jdbc,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            TokenStateService tokenStateService,
            BusinessService businessService,
            GoogleTokenVerifier googleTokenVerifier,
            Clock clock,
            @Value("${villagov.auth.refresh-ttl-days:30}") long refreshTtlDays) {
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.tokenStateService = tokenStateService;
        this.businessService = businessService;
        this.googleTokenVerifier = googleTokenVerifier;
        this.clock = clock;
        this.refreshTtlDays = refreshTtlDays;
    }

    @Transactional
    public AuthResponse registerOperator(RegisterOperatorRequest req) {
        String email = normalizeEmail(req.email());
        if (emailExists(email)) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "EMAIL_ALREADY_EXISTS", "An account with this email already exists.");
        }

        Instant now = clock.instant();
        UUID tenantId = UUID.randomUUID();
        String slug = uniqueTenantSlug(req.businessName(), tenantId);

        String businessName = req.businessName().trim();
        String wa = trimOrNull(req.whatsappPhone());
        String iban = trimOrNull(req.ibanInfo());
        String holder = trimOrNull(req.accountHolder());

        jdbc.sql("""
                INSERT INTO tenants (id, name, slug, whatsapp_phone, iban_info, account_holder, created_at)
                VALUES (:id, :name, :slug, :wa, :iban, :holder, :now)
                """)
                .param("id", tenantId)
                .param("name", businessName)
                .param("slug", slug)
                .param("wa", wa)
                .param("iban", iban)
                .param("holder", holder)
                .param("now", Timestamp.from(now))
                .update();

        businessService.createDefaultForTenant(tenantId, businessName, wa, iban, holder, now);

        UUID userId = UUID.randomUUID();
        String fullName = req.fullName().trim();
        jdbc.sql("""
                INSERT INTO users (id, tenant_id, email, password_hash, full_name, role, active, created_at)
                VALUES (:id, :tenantId, :email, :hash, :fullName, 'OPERATOR', TRUE, :now)
                """)
                .param("id", userId)
                .param("tenantId", tenantId)
                .param("email", email)
                .param("hash", passwordEncoder.encode(req.password()))
                .param("fullName", fullName)
                .param("now", Timestamp.from(now))
                .update();

        AuthPrincipal principal = new AuthPrincipal(userId, tenantId, email, fullName, UserRole.OPERATOR, 1);
        return issueAuthSession(principal, now);
    }

    @Transactional
    public AuthResponse login(LoginRequest req) {
        String identifier = req.email() == null ? "" : req.email().trim();
        UserRow user;
        if (identifier.contains("@")) {
            user = findUserByEmail(normalizeEmail(identifier))
                    .orElseThrow(() -> new ApiException(
                            HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Invalid email or password."));
            if (!user.active() || !passwordEncoder.matches(req.password(), user.passwordHash())) {
                throw new ApiException(
                        HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Invalid email or password.");
            }
        } else {
            List<UserRow> candidates = findOperatorsByPhone(identifier);
            List<UserRow> matched = candidates.stream()
                    .filter(u -> u.active() && passwordEncoder.matches(req.password(), u.passwordHash()))
                    .toList();
            if (matched.isEmpty()) {
                throw new ApiException(
                        HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Invalid email or password.");
            }
            if (matched.size() > 1) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "AMBIGUOUS_PHONE_LOGIN",
                        "Multiple operator accounts share this phone number; please sign in with your email address.");
            }
            user = matched.get(0);
        }

        AuthPrincipal principal = new AuthPrincipal(
                user.id(), user.tenantId(), user.email(), user.fullName(), user.role(), user.tokenVersion());
        return issueAuthSession(principal, clock.instant());
    }

    @Transactional(noRollbackFor = ApiException.class)
    public AuthResponse refresh(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_REFRESH_TOKEN", "Missing refresh token.");
        }
        Instant now = clock.instant();
        String tokenHash = sha256Hex(rawRefreshToken.trim());

        record RefreshRow(UUID id, UUID userId, Instant expiresAt, Instant revokedAt) {}

        RefreshRow row = jdbc.sql("""
                SELECT id, user_id, expires_at, revoked_at
                  FROM refresh_tokens
                 WHERE token_hash = :hash
                 FOR UPDATE
                """)
                .param("hash", tokenHash)
                .query((rs, rowNum) -> {
                    Timestamp revoked = rs.getTimestamp("revoked_at");
                    return new RefreshRow(
                            rs.getObject("id", UUID.class),
                            rs.getObject("user_id", UUID.class),
                            rs.getTimestamp("expires_at").toInstant(),
                            revoked != null ? revoked.toInstant() : null);
                })
                .optional()
                .orElseThrow(() -> new ApiException(
                        HttpStatus.UNAUTHORIZED, "INVALID_REFRESH_TOKEN", "Invalid refresh token."));

        // Replay detection: reusing an already revoked token invalidates all active tokens for that user.
        if (row.revokedAt() != null) {
            revokeAllRefreshTokensForUser(row.userId(), now);
            throw new ApiException(
                    HttpStatus.UNAUTHORIZED,
                    "INVALID_REFRESH_TOKEN",
                    "Refresh token has already been used. Please sign in again.");
        }
        if (!row.expiresAt().isAfter(now)) {
            jdbc.sql("UPDATE refresh_tokens SET revoked_at = :now WHERE id = :id")
                    .param("now", Timestamp.from(now))
                    .param("id", row.id())
                    .update();
            throw new ApiException(
                    HttpStatus.UNAUTHORIZED, "INVALID_REFRESH_TOKEN", "Refresh token has expired.");
        }

        UserRow user = findUserById(row.userId())
                .filter(UserRow::active)
                .orElseThrow(() -> {
                    revokeAllRefreshTokensForUser(row.userId(), now);
                    return new ApiException(
                            HttpStatus.UNAUTHORIZED, "INVALID_REFRESH_TOKEN", "User account is inactive.");
                });

        jdbc.sql("UPDATE refresh_tokens SET revoked_at = :now WHERE id = :id")
                .param("now", Timestamp.from(now))
                .param("id", row.id())
                .update();

        AuthPrincipal principal = new AuthPrincipal(
                user.id(), user.tenantId(), user.email(), user.fullName(), user.role(), user.tokenVersion());
        return issueAuthSession(principal, now);
    }

    @Transactional
    public void logout(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return;
        }
        String tokenHash = sha256Hex(rawRefreshToken.trim());
        jdbc.sql("""
                UPDATE refresh_tokens
                   SET revoked_at = :now
                 WHERE token_hash = :hash
                   AND revoked_at IS NULL
                """)
                .param("now", Timestamp.from(clock.instant()))
                .param("hash", tokenHash)
                .update();
    }

    @Transactional
    public GoogleLoginResponse googleLogin(GoogleLoginRequest req) {
        VerifiedGoogleUser googleUser = googleTokenVerifier.verify(req.idToken());
        String email = normalizeEmail(googleUser.email());
        Instant now = clock.instant();

        // 1. Existing linked Google identity
        UUID linkedUserId = jdbc.sql("""
                SELECT user_id
                  FROM user_oauth_identities
                 WHERE provider = 'GOOGLE'
                   AND provider_subject = :sub
                """)
                .param("sub", googleUser.subject())
                .query(UUID.class)
                .optional()
                .orElse(null);

        if (linkedUserId != null) {
            UserRow user = findUserById(linkedUserId)
                    .orElseThrow(() -> new ApiException(
                            HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Account not found."));
            requireActiveOperator(user);
            AuthPrincipal principal = new AuthPrincipal(
                    user.id(), user.tenantId(), user.email(), user.fullName(), user.role(), user.tokenVersion());
            return new GoogleLoginResponse(false, email, googleUser.fullName(), issueAuthSession(principal, now));
        }

        // 2. Existing user matching verified Google email -> auto-link (reject conflicting Google subject)
        UserRow existingByEmail = findUserByEmail(email).orElse(null);
        if (existingByEmail != null) {
            requireActiveOperator(existingByEmail);
            String existingSub = jdbc.sql("""
                    SELECT provider_subject
                      FROM user_oauth_identities
                     WHERE user_id = :userId
                       AND provider = 'GOOGLE'
                    """)
                    .param("userId", existingByEmail.id())
                    .query(String.class)
                    .optional()
                    .orElse(null);
            if (existingSub != null && !existingSub.equals(googleUser.subject())) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "OAUTH_ACCOUNT_CONFLICT",
                        "This account is already linked to a different Google identity.");
            }
            if (existingSub == null) {
                jdbc.sql("""
                        INSERT INTO user_oauth_identities (id, user_id, provider, provider_subject, email, created_at)
                        VALUES (:id, :userId, 'GOOGLE', :sub, :email, :now)
                        """)
                        .param("id", UUID.randomUUID())
                        .param("userId", existingByEmail.id())
                        .param("sub", googleUser.subject())
                        .param("email", email)
                        .param("now", Timestamp.from(now))
                        .update();
            }
            AuthPrincipal principal = new AuthPrincipal(
                    existingByEmail.id(),
                    existingByEmail.tenantId(),
                    existingByEmail.email(),
                    existingByEmail.fullName(),
                    existingByEmail.role(),
                    existingByEmail.tokenVersion());
            return new GoogleLoginResponse(false, email, googleUser.fullName(), issueAuthSession(principal, now));
        }

        // 3. New operator account -> ask for businessName in one step before creating tenant
        String businessName = trimOrNull(req.businessName());
        if (businessName == null) {
            return new GoogleLoginResponse(true, email, googleUser.fullName(), null);
        }

        UUID tenantId = UUID.randomUUID();
        String slug = uniqueTenantSlug(businessName, tenantId);
        String wa = trimOrNull(req.whatsappPhone());

        jdbc.sql("""
                INSERT INTO tenants (id, name, slug, whatsapp_phone, created_at)
                VALUES (:id, :name, :slug, :wa, :now)
                """)
                .param("id", tenantId)
                .param("name", businessName)
                .param("slug", slug)
                .param("wa", wa)
                .param("now", Timestamp.from(now))
                .update();

        businessService.createDefaultForTenant(tenantId, businessName, wa, null, null, now);

        UUID userId = UUID.randomUUID();
        String randomPassword = B64_URL_ENC.encodeToString(randomBytes(32));
        jdbc.sql("""
                INSERT INTO users (id, tenant_id, email, password_hash, full_name, role, active, created_at)
                VALUES (:id, :tenantId, :email, :hash, :fullName, 'OPERATOR', TRUE, :now)
                """)
                .param("id", userId)
                .param("tenantId", tenantId)
                .param("email", email)
                .param("hash", passwordEncoder.encode(randomPassword))
                .param("fullName", googleUser.fullName())
                .param("now", Timestamp.from(now))
                .update();

        jdbc.sql("""
                INSERT INTO user_oauth_identities (id, user_id, provider, provider_subject, email, created_at)
                VALUES (:id, :userId, 'GOOGLE', :sub, :email, :now)
                """)
                .param("id", UUID.randomUUID())
                .param("userId", userId)
                .param("sub", googleUser.subject())
                .param("email", email)
                .param("now", Timestamp.from(now))
                .update();

        AuthPrincipal principal = new AuthPrincipal(
                userId, tenantId, email, googleUser.fullName(), UserRole.OPERATOR, 1);
        return new GoogleLoginResponse(false, email, googleUser.fullName(), issueAuthSession(principal, now));
    }

    public MeResponse me() {
        AuthPrincipal p = TenantContext.requirePrincipal();
        return new MeResponse(
                new UserProfile(p.userId(), p.tenantId(), p.email(), p.fullName(), p.role()),
                getTenantById(p.tenantId()));
    }

    @Transactional
    public void changePassword(ChangePasswordRequest req) {
        AuthPrincipal p = TenantContext.requirePrincipal();
        UserRow user = findUserById(p.userId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "User not found."));
        if (!passwordEncoder.matches(req.currentPassword(), user.passwordHash())) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_CURRENT_PASSWORD",
                    "Current password is incorrect.");
        }
        jdbc.sql("UPDATE users SET password_hash = :hash, token_version = token_version + 1 WHERE id = :id")
                .param("hash", passwordEncoder.encode(req.newPassword()))
                .param("id", p.userId())
                .update();
        revokeAllRefreshTokensForUser(p.userId(), clock.instant());
        tokenStateService.evictAfterCommit(p.userId());
    }

    public TenantProfile getCurrentTenant() {
        return getTenantById(TenantContext.requireTenantId());
    }

    @Transactional
    public TenantProfile updateCurrentTenant(UpdateTenantRequest req) {
        UUID tenantId = TenantContext.requireTenantId();
        TenantProfile existing = getTenantById(tenantId);
        String name = req.name() != null && !req.name().isBlank() ? req.name().trim() : existing.name();
        String wa = req.whatsappPhone() != null ? trimOrNull(req.whatsappPhone()) : existing.whatsappPhone();
        String iban = req.ibanInfo() != null ? trimOrNull(req.ibanInfo()) : existing.ibanInfo();
        String holder = req.accountHolder() != null ? trimOrNull(req.accountHolder()) : existing.accountHolder();

        jdbc.sql("""
                UPDATE tenants
                   SET name = :name,
                       whatsapp_phone = :wa,
                       iban_info = :iban,
                       account_holder = :holder
                 WHERE id = :id
                """)
                .param("name", name)
                .param("wa", wa)
                .param("iban", iban)
                .param("holder", holder)
                .param("id", tenantId)
                .update();
        businessService.syncSingleBusinessFromTenantUpdate(tenantId, name, wa, iban, holder);
        return getTenantById(tenantId);
    }

    @Transactional
    public OwnerSummary createOrAssignOwner(CreateOrAssignOwnerRequest req) {
        UUID tenantId = TenantContext.requireTenantId();
        String email = normalizeEmail(req.email());

        // Verify every target property belongs to this tenant
        for (UUID propId : req.propertyIds()) {
            Integer owned = jdbc.sql("SELECT COUNT(*) FROM properties WHERE id = :pid AND tenant_id = :tid")
                    .param("pid", propId)
                    .param("tid", tenantId)
                    .query(Integer.class)
                    .single();
            if (owned == null || owned == 0) {
                throw new ApiException(
                        HttpStatus.NOT_FOUND,
                        "PROPERTY_NOT_FOUND",
                        "Property does not belong to current tenant: " + propId);
            }
        }

        UserRow existing = findUserByEmail(email).orElse(null);
        UUID ownerId;
        if (existing != null) {
            if (!existing.tenantId().equals(tenantId) || existing.role() != UserRole.OWNER) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "EMAIL_ALREADY_EXISTS",
                        "Email is already registered to another role or business.");
            }
            ownerId = existing.id();
        } else {
            if (req.temporaryPassword() == null || req.temporaryPassword().length() < 8) {
                throw new ApiException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        "PASSWORD_REQUIRED",
                        "temporaryPassword (min 8 chars) is required when creating a new owner account.");
            }
            ownerId = UUID.randomUUID();
            jdbc.sql("""
                    INSERT INTO users (id, tenant_id, email, password_hash, full_name, role, active, created_at)
                    VALUES (:id, :tenantId, :email, :hash, :fullName, 'OWNER', TRUE, :now)
                    """)
                    .param("id", ownerId)
                    .param("tenantId", tenantId)
                    .param("email", email)
                    .param("hash", passwordEncoder.encode(req.temporaryPassword()))
                    .param("fullName", req.fullName().trim())
                    .param("now", Timestamp.from(clock.instant()))
                    .update();
        }

        Instant now = clock.instant();
        for (UUID propId : req.propertyIds()) {
            jdbc.sql("""
                    INSERT INTO owner_property_access (owner_user_id, property_id, created_at)
                    VALUES (:uid, :pid, :now)
                    ON CONFLICT (owner_user_id, property_id) DO NOTHING
                    """)
                    .param("uid", ownerId)
                    .param("pid", propId)
                    .param("now", Timestamp.from(now))
                    .update();
        }

        return listOwners().stream()
                .filter(o -> o.ownerId().equals(ownerId))
                .findFirst()
                .orElseThrow();
    }

    public List<OwnerSummary> listOwners() {
        UUID tenantId = TenantContext.requireTenantId();
        Map<UUID, OwnerSummary> map = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT u.id, u.full_name, u.email, u.active, opa.property_id
                  FROM users u
                  LEFT JOIN owner_property_access opa ON opa.owner_user_id = u.id
                 WHERE u.tenant_id = :tid AND u.role = 'OWNER'
                 ORDER BY u.created_at DESC
                """)
                .param("tid", tenantId)
                .query((rs, rowNum) -> {
                    UUID uid = rs.getObject("id", UUID.class);
                    OwnerSummary summary = map.computeIfAbsent(uid, k -> {
                        try {
                            return new OwnerSummary(
                                    uid,
                                    rs.getString("full_name"),
                                    rs.getString("email"),
                                    rs.getBoolean("active"),
                                    new ArrayList<>());
                        } catch (java.sql.SQLException e) {
                            throw new IllegalStateException(e);
                        }
                    });
                    UUID pid = rs.getObject("property_id", UUID.class);
                    if (pid != null) {
                        summary.assignedPropertyIds().add(pid);
                    }
                    return null;
                })
                .list();
        return List.copyOf(map.values());
    }

    @Transactional
    public void revokeOwnerPropertyAccess(UUID ownerId, UUID propertyId) {
        UUID tenantId = TenantContext.requireTenantId();
        int deleted = jdbc.sql("""
                DELETE FROM owner_property_access opa
                 USING users u, properties p
                 WHERE opa.owner_user_id = u.id
                   AND opa.property_id = p.id
                   AND opa.owner_user_id = :uid
                   AND opa.property_id = :pid
                   AND u.tenant_id = :tid
                   AND p.tenant_id = :tid
                """)
                .param("uid", ownerId)
                .param("pid", propertyId)
                .param("tid", tenantId)
                .update();
        if (deleted == 0) {
            throw new ApiException(
                    HttpStatus.NOT_FOUND, "OWNER_ACCESS_NOT_FOUND", "Owner property assignment not found.");
        }
    }

    public TenantProfile getTenantById(UUID tenantId) {
        return jdbc.sql("""
                SELECT id, name, slug, whatsapp_phone, iban_info, account_holder, created_at
                  FROM tenants
                 WHERE id = :id
                """)
                .param("id", tenantId)
                .query((rs, rowNum) -> new TenantProfile(
                        rs.getObject("id", UUID.class),
                        rs.getString("name"),
                        rs.getString("slug"),
                        rs.getString("whatsapp_phone"),
                        rs.getString("iban_info"),
                        rs.getString("account_holder"),
                        rs.getTimestamp("created_at").toInstant()))
                .single();
    }

    private boolean emailExists(String email) {
        Integer cnt = jdbc.sql("SELECT COUNT(*) FROM users WHERE email = :email")
                .param("email", email)
                .query(Integer.class)
                .single();
        return cnt != null && cnt > 0;
    }

    private java.util.Optional<UserRow> findUserByEmail(String email) {
        return jdbc.sql("""
                SELECT id, tenant_id, email, password_hash, full_name, role, active, token_version
                  FROM users
                 WHERE email = :email
                """)
                .param("email", email)
                .query(this::mapUser)
                .optional();
    }

    private List<UserRow> findOperatorsByPhone(String rawPhone) {
        String digits = rawPhone.replaceAll("[^0-9]", "");
        if (digits.length() < 10) {
            return List.of();
        }
        String last10 = digits.substring(digits.length() - 10);
        return jdbc.sql("""
                SELECT DISTINCT u.id, u.tenant_id, u.email, u.password_hash, u.full_name, u.role, u.active, u.token_version
                  FROM users u
                  JOIN tenants t ON t.id = u.tenant_id
                  LEFT JOIN businesses b ON b.tenant_id = u.tenant_id
                 WHERE u.role = 'OPERATOR'
                   AND u.active = TRUE
                   AND (
                       RIGHT(REGEXP_REPLACE(COALESCE(t.whatsapp_phone, ''), '[^0-9]', '', 'g'), 10) = :last10
                       OR RIGHT(REGEXP_REPLACE(COALESCE(b.whatsapp_phone, ''), '[^0-9]', '', 'g'), 10) = :last10
                   )
                 LIMIT 20
                """)
                .param("last10", last10)
                .query(this::mapUser)
                .list();
    }

    private java.util.Optional<UserRow> findUserById(UUID id) {
        return jdbc.sql("""
                SELECT id, tenant_id, email, password_hash, full_name, role, active, token_version
                  FROM users
                 WHERE id = :id
                """)
                .param("id", id)
                .query(this::mapUser)
                .optional();
    }

    private UserRow mapUser(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new UserRow(
                rs.getObject("id", UUID.class),
                rs.getObject("tenant_id", UUID.class),
                rs.getString("email"),
                rs.getString("password_hash"),
                rs.getString("full_name"),
                UserRole.valueOf(rs.getString("role")),
                rs.getBoolean("active"),
                rs.getInt("token_version"));
    }

    public static String slugify(String raw, String fallbackSuffix) {
        String ascii = Normalizer.normalize(
                        raw.replace('ı', 'i').replace('İ', 'i'), Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("(^-|-$)", "");
        if (ascii.isBlank()) {
            ascii = "villagov";
        }
        if (ascii.length() > 70) {
            ascii = ascii.substring(0, 70);
        }
        return ascii + "-" + fallbackSuffix;
    }

    private String uniqueTenantSlug(String businessName, UUID tenantId) {
        return slugify(businessName, tenantId.toString().substring(0, 6));
    }

    private static String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private static String trimOrNull(String val) {
        if (val == null || val.isBlank()) {
            return null;
        }
        return val.trim();
    }

    private AuthResponse issueAuthSession(AuthPrincipal principal, Instant now) {
        IssuedToken issued = jwtService.issue(principal);
        String rawRefreshToken = B64_URL_ENC.encodeToString(randomBytes(32));
        String refreshHash = sha256Hex(rawRefreshToken);
        Instant refreshExpiresAt = now.plus(refreshTtlDays, ChronoUnit.DAYS);
        jdbc.sql("""
                INSERT INTO refresh_tokens (id, user_id, token_hash, expires_at, created_at)
                VALUES (:id, :userId, :hash, :expiresAt, :now)
                """)
                .param("id", UUID.randomUUID())
                .param("userId", principal.userId())
                .param("hash", refreshHash)
                .param("expiresAt", Timestamp.from(refreshExpiresAt))
                .param("now", Timestamp.from(now))
                .update();
        return new AuthResponse(
                issued.token(),
                issued.expiresAt(),
                rawRefreshToken,
                new UserProfile(
                        principal.userId(),
                        principal.tenantId(),
                        principal.email(),
                        principal.fullName(),
                        principal.role()),
                getTenantById(principal.tenantId()));
    }

    private void revokeAllRefreshTokensForUser(UUID userId, Instant now) {
        jdbc.sql("""
                UPDATE refresh_tokens
                   SET revoked_at = :now
                 WHERE user_id = :userId
                   AND revoked_at IS NULL
                """)
                .param("now", Timestamp.from(now))
                .param("userId", userId)
                .update();
    }

    private static void requireActiveOperator(UserRow user) {
        if (!user.active()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Account is inactive.");
        }
        if (user.role() != UserRole.OPERATOR) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "INSUFFICIENT_ROLE",
                    "Google Sign-In is only available for operator accounts.");
        }
    }

    private static byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        SECURE_RANDOM.nextBytes(bytes);
        return bytes;
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
