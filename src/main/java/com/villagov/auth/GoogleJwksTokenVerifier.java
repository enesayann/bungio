package com.villagov.auth;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.villagov.common.ApiException;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Verifies Google OIDC ID tokens locally against Google's public JWKS (RS256) using JDK 21 crypto APIs.
 */
@Component
public class GoogleJwksTokenVerifier implements GoogleTokenVerifier {

    private static final Set<String> VALID_ISSUERS = Set.of("https://accounts.google.com", "accounts.google.com");
    private static final Base64.Decoder B64_URL = Base64.getUrlDecoder();
    private static final Duration CACHE_TTL = Duration.ofHours(1);
    private static final Duration MIN_REFRESH_GAP = Duration.ofSeconds(60);

    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final String googleClientId;
    private final String jwksUrl;
    private final HttpClient httpClient;

    private volatile Map<String, PublicKey> cachedKeys = Map.of();
    private volatile Instant lastFetchedAt = Instant.EPOCH;

    public GoogleJwksTokenVerifier(
            ObjectMapper objectMapper,
            Clock clock,
            @Value("${villagov.auth.google-client-id:}") String googleClientId,
            @Value("${villagov.auth.google-jwks-url:https://www.googleapis.com/oauth2/v3/certs}") String jwksUrl) {
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.googleClientId = googleClientId == null ? "" : googleClientId.trim();
        this.jwksUrl = jwksUrl == null ? "" : jwksUrl.trim();
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    @Override
    public boolean isConfigured() {
        return !googleClientId.isEmpty() && !jwksUrl.isEmpty();
    }

    @Override
    public VerifiedGoogleUser verify(String idToken) {
        if (!isConfigured()) {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "GOOGLE_AUTH_NOT_CONFIGURED",
                    "Google Sign-In is not configured on this server.");
        }
        if (idToken == null || idToken.isBlank()) {
            throw invalidToken("Missing Google ID token.");
        }
        String[] parts = idToken.split("\\.");
        if (parts.length != 3) {
            throw invalidToken("Malformed Google ID token.");
        }

        try {
            Map<String, Object> header = objectMapper.readValue(
                    B64_URL.decode(parts[0]), new TypeReference<>() {});
            String alg = asString(header.get("alg"));
            String kid = asString(header.get("kid"));
            if (!"RS256".equals(alg) || kid == null || kid.isBlank()) {
                throw invalidToken("Unsupported Google token algorithm or missing key id.");
            }

            PublicKey publicKey = resolvePublicKey(kid);
            if (publicKey == null) {
                throw invalidToken("Google signing key not found.");
            }

            byte[] signingInput = (parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII);
            byte[] signatureBytes = B64_URL.decode(parts[2]);
            Signature verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(publicKey);
            verifier.update(signingInput);
            if (!verifier.verify(signatureBytes)) {
                throw invalidToken("Invalid Google token signature.");
            }

            Map<String, Object> claims = objectMapper.readValue(
                    B64_URL.decode(parts[1]), new TypeReference<>() {});
            String iss = asString(claims.get("iss"));
            if (iss == null || !VALID_ISSUERS.contains(iss)) {
                throw invalidToken("Invalid Google token issuer.");
            }

            if (!audienceMatches(claims.get("aud"))) {
                throw invalidToken("Google token audience does not match this application.");
            }

            Number exp = claims.get("exp") instanceof Number n ? n : null;
            if (exp == null || clock.instant().getEpochSecond() >= exp.longValue()) {
                throw invalidToken("Google token has expired.");
            }

            String sub = asString(claims.get("sub"));
            String email = asString(claims.get("email"));
            boolean emailVerified = isTrue(claims.get("email_verified"));
            if (sub == null || sub.isBlank() || email == null || email.isBlank()) {
                throw invalidToken("Google token is missing subject or email.");
            }
            if (!emailVerified) {
                throw invalidToken("Google account email is not verified.");
            }

            String fullName = asString(claims.get("name"));
            if (fullName == null || fullName.isBlank()) {
                fullName = email.substring(0, email.indexOf('@') > 0 ? email.indexOf('@') : email.length());
            }

            return new VerifiedGoogleUser(sub, email.trim().toLowerCase(Locale.ROOT), fullName.trim(), true);
        } catch (ApiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw invalidToken("Invalid Google ID token.");
        }
    }

    private PublicKey resolvePublicKey(String kid) {
        Instant now = clock.instant();
        Map<String, PublicKey> keys = cachedKeys;
        if (keys.isEmpty() || Duration.between(lastFetchedAt, now).compareTo(CACHE_TTL) >= 0) {
            keys = refreshKeys(now, false);
        }
        PublicKey match = keys.get(kid);
        if (match == null && Duration.between(lastFetchedAt, now).compareTo(MIN_REFRESH_GAP) >= 0) {
            keys = refreshKeys(now, true);
            match = keys.get(kid);
        }
        return match;
    }

    private synchronized Map<String, PublicKey> refreshKeys(Instant now, boolean force) {
        if (!force && !cachedKeys.isEmpty() && Duration.between(lastFetchedAt, now).compareTo(CACHE_TTL) < 0) {
            return cachedKeys;
        }
        if (force && Duration.between(lastFetchedAt, now).compareTo(MIN_REFRESH_GAP) < 0) {
            return cachedKeys;
        }
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(jwksUrl))
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw invalidToken("Could not load Google signing certificates.");
            }
            JsonNode root = objectMapper.readTree(response.body());
            JsonNode keysNode = root.path("keys");
            if (!keysNode.isArray()) {
                throw invalidToken("Invalid Google JWKS payload.");
            }
            KeyFactory keyFactory = KeyFactory.getInstance("RSA");
            Map<String, PublicKey> parsed = new HashMap<>();
            for (JsonNode keyNode : keysNode) {
                String kty = keyNode.path("kty").asText("");
                String kid = keyNode.path("kid").asText("");
                String nB64 = keyNode.path("n").asText("");
                String eB64 = keyNode.path("e").asText("");
                if (!"RSA".equals(kty) || kid.isBlank() || nB64.isBlank() || eB64.isBlank()) {
                    continue;
                }
                BigInteger modulus = new BigInteger(1, B64_URL.decode(nB64));
                BigInteger exponent = new BigInteger(1, B64_URL.decode(eB64));
                parsed.put(kid, keyFactory.generatePublic(new RSAPublicKeySpec(modulus, exponent)));
            }
            if (parsed.isEmpty()) {
                throw invalidToken("No valid RSA keys found in Google JWKS.");
            }
            cachedKeys = Map.copyOf(parsed);
            lastFetchedAt = now;
            return cachedKeys;
        } catch (ApiException ex) {
            throw ex;
        } catch (Exception ex) {
            if (!cachedKeys.isEmpty()) {
                return cachedKeys;
            }
            throw invalidToken("Failed to fetch Google signing certificates.");
        }
    }

    private boolean audienceMatches(Object aud) {
        if (aud instanceof String s) {
            return googleClientId.equals(s);
        }
        if (aud instanceof List<?> list) {
            return list.stream().anyMatch(item -> googleClientId.equals(String.valueOf(item)));
        }
        return false;
    }

    private static String asString(Object val) {
        return val instanceof String s ? s : null;
    }

    private static boolean isTrue(Object val) {
        if (val instanceof Boolean b) {
            return b;
        }
        if (val instanceof String s) {
            return "true".equalsIgnoreCase(s);
        }
        return false;
    }

    private static ApiException invalidToken(String message) {
        return new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_GOOGLE_TOKEN", message);
    }
}
