package com.villagov.auth;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.villagov.common.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * RFC 7519 HS256 JWT issuer and constant-time verifier using standard JDK HmacSHA256.
 */
@Service
public class JwtService {

    private static final Base64.Encoder B64_ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64_DEC = Base64.getUrlDecoder();
    private static final String HEADER_B64 =
            B64_ENC.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));

    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final byte[] secretBytes;
    private final long ttlHours;

    public JwtService(
            ObjectMapper objectMapper,
            Clock clock,
            @Value("${villagov.auth.jwt-secret:villagov-local-dev-jwt-secret-must-be-at-least-32-chars}")
                    String jwtSecret,
            @Value("${villagov.auth.jwt-ttl-hours:24}") long ttlHours) {
        if (jwtSecret == null || jwtSecret.length() < 32) {
            throw new IllegalArgumentException("villagov.auth.jwt-secret must be at least 32 characters.");
        }
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.secretBytes = jwtSecret.getBytes(StandardCharsets.UTF_8);
        this.ttlHours = ttlHours;
    }

    public record IssuedToken(String token, Instant expiresAt) {}

    public IssuedToken issue(AuthPrincipal principal) {
        Instant now = clock.instant();
        Instant exp = now.plus(ttlHours, ChronoUnit.HOURS);

        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("sub", principal.userId().toString());
        claims.put("tid", principal.tenantId().toString());
        claims.put("email", principal.email());
        claims.put("name", principal.fullName());
        claims.put("role", principal.role().name());
        claims.put("tv", principal.tokenVersion());
        claims.put("iat", now.getEpochSecond());
        claims.put("exp", exp.getEpochSecond());

        try {
            String payloadB64 = B64_ENC.encodeToString(objectMapper.writeValueAsBytes(claims));
            String signingInput = HEADER_B64 + "." + payloadB64;
            String sigB64 = B64_ENC.encodeToString(hmacSha256(signingInput));
            return new IssuedToken(signingInput + "." + sigB64, exp);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to issue JWT", ex);
        }
    }

    public AuthPrincipal verify(String token) {
        if (token == null || token.isBlank()) {
            throw unauthorized("Missing JWT token.");
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            throw unauthorized("Malformed JWT token.");
        }
        try {
            String signingInput = parts[0] + "." + parts[1];
            byte[] expectedSig = hmacSha256(signingInput);
            byte[] providedSig = B64_DEC.decode(parts[2]);
            if (!MessageDigest.isEqual(expectedSig, providedSig)) {
                throw unauthorized("Invalid JWT signature.");
            }

            byte[] payloadJson = B64_DEC.decode(parts[1]);
            Map<String, Object> claims = objectMapper.readValue(payloadJson, new TypeReference<>() {});
            Number expNum = (Number) claims.get("exp");
            if (expNum == null || clock.instant().getEpochSecond() >= expNum.longValue()) {
                throw unauthorized("JWT token has expired.");
            }

            Number tvNum = (Number) claims.get("tv");
            int tokenVersion = tvNum != null ? tvNum.intValue() : 1;

            return new AuthPrincipal(
                    UUID.fromString((String) claims.get("sub")),
                    UUID.fromString((String) claims.get("tid")),
                    (String) claims.get("email"),
                    (String) claims.get("name"),
                    UserRole.valueOf((String) claims.get("role")),
                    tokenVersion);
        } catch (ApiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw unauthorized("Invalid JWT token.");
        }
    }

    private byte[] hmacSha256(String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secretBytes, "HmacSHA256"));
        return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
    }

    private static ApiException unauthorized(String message) {
        return new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_TOKEN", message);
    }
}
