package com.ossdigest.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;

@Service
public class JwtService {

    private static final String DEFAULT_INSECURE_SECRET = "change-me-to-a-secure-256-bit-random-secret-key";
    private static final String PURPOSE_SESSION = "session";
    private static final String PURPOSE_SUB_ACTION_PREFIX = "sub-action:";
    private static final Set<String> ALLOWED_ACTIONS = Set.of("pause", "unsubscribe");
    private static final int MAX_TOKEN_LENGTH = 4096;

    private final JwtEncoder jwtEncoder;
    private final JwtDecoder jwtDecoder;

    public JwtService(@Value("${app.jwt-secret:}") String secret) {
        if (secret == null || secret.isBlank() || secret.length() < 32 || DEFAULT_INSECURE_SECRET.equals(secret.trim())) {
            throw new IllegalStateException(
                    "JWT_SECRET must be set to a non-default secret of at least 32 characters"
            );
        }
        SecretKey secretKey = deriveKey(secret);
        this.jwtEncoder = NimbusJwtEncoder.withSecretKey(secretKey)
                .algorithm(MacAlgorithm.HS256)
                .build();
        this.jwtDecoder = NimbusJwtDecoder.withSecretKey(secretKey)
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
    }

    private SecretKey deriveKey(String secret) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(secret.getBytes(StandardCharsets.UTF_8));
            return new SecretKeySpec(hash, "HmacSHA256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public String generateToken(Long userId, String username) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .subject(String.valueOf(userId))
                .claim("username", username)
                .claim("purpose", PURPOSE_SESSION)
                .issuedAt(now)
                .expiresAt(now.plus(7, ChronoUnit.DAYS))
                .build();
        return encode(claims);
    }

    public Long parseUserId(String token) {
        Jwt jwt = decode(token);
        if (!PURPOSE_SESSION.equals(jwt.getClaimAsString("purpose"))) {
            throw new IllegalArgumentException("Invalid session token");
        }
        String subject = jwt.getSubject();
        if (subject == null || subject.isBlank()) {
            throw new IllegalArgumentException("Missing token subject");
        }
        return Long.parseLong(subject);
    }

    public String generateSubscriptionActionToken(Long userId, Long subscriptionId, String action) {
        if (action == null || !ALLOWED_ACTIONS.contains(action)) {
            throw new IllegalArgumentException("Unsupported subscription action: " + action);
        }
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .subject(String.valueOf(userId))
                .claim("subId", subscriptionId)
                .claim("purpose", PURPOSE_SUB_ACTION_PREFIX + action)
                .issuedAt(now)
                .expiresAt(now.plus(30, ChronoUnit.DAYS))
                .build();
        return encode(claims);
    }

    public SubscriptionAction parseSubscriptionActionToken(String token, String expectedAction) {
        if (expectedAction == null || !ALLOWED_ACTIONS.contains(expectedAction)) {
            throw new IllegalArgumentException("Unsupported subscription action");
        }
        Jwt jwt = decode(token);
        String expectedPurpose = PURPOSE_SUB_ACTION_PREFIX + expectedAction;
        if (!expectedPurpose.equals(jwt.getClaimAsString("purpose"))) {
            throw new IllegalArgumentException("Invalid action token");
        }
        String subject = jwt.getSubject();
        Object subIdObj = jwt.getClaim("subId");
        if (subject == null || subject.isBlank() || !(subIdObj instanceof Number subIdNum)) {
            throw new IllegalArgumentException("Malformed action token");
        }
        Long userId = Long.parseLong(subject);
        return new SubscriptionAction(userId, subIdNum.longValue(), expectedAction);
    }

    private String encode(JwtClaimsSet claims) {
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    private Jwt decode(String token) {
        if (token == null || token.isBlank() || token.length() > MAX_TOKEN_LENGTH) {
            throw new IllegalArgumentException("Invalid token");
        }
        int firstDot = token.indexOf('.');
        int secondDot = firstDot < 0 ? -1 : token.indexOf('.', firstDot + 1);
        if (firstDot <= 0 || secondDot <= firstDot + 1 || token.indexOf('.', secondDot + 1) >= 0) {
            throw new IllegalArgumentException("Invalid token");
        }
        Jwt jwt = jwtDecoder.decode(token);
        Instant expiresAt = jwt.getExpiresAt();
        if (expiresAt == null || !Instant.now().isBefore(expiresAt)) {
            throw new IllegalArgumentException("Expired or missing expiration");
        }
        return jwt;
    }

    public record SubscriptionAction(Long userId, Long subscriptionId, String action) {
    }
}
