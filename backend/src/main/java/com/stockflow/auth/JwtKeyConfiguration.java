package com.stockflow.auth;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.SecurityContext;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.beans.factory.annotation.Value;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

@Configuration
@ConditionalOnProperty(prefix = "stockflow.auth.jwt", name = "enabled", havingValue = "true")
class JwtKeyConfiguration {
    static final Duration ACCESS_TOKEN_LIFETIME = Duration.ofMinutes(10);

    @Bean
    RSAKey stockFlowRsaKey(ResourceLoader resources,
            @Value("${stockflow.auth.jwt.private-key-location}") String privateLocation,
            @Value("${stockflow.auth.jwt.public-key-location}") String publicLocation,
            @Value("${stockflow.auth.jwt.key-id}") String keyId) {
        try {
            RSAPrivateKey privateKey = (RSAPrivateKey) KeyFactory.getInstance("RSA")
                    .generatePrivate(new PKCS8EncodedKeySpec(readPem(resources.getResource(privateLocation), "PRIVATE KEY")));
            RSAPublicKey publicKey = (RSAPublicKey) KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(readPem(resources.getResource(publicLocation), "PUBLIC KEY")));
            if (privateKey.getModulus().bitLength() < 2048 || !privateKey.getModulus().equals(publicKey.getModulus())) {
                throw new IllegalStateException("JWT signing keys must be a matching RSA pair of at least 2048 bits.");
            }
            if (keyId == null || keyId.isBlank() || !matches(privateKey, publicKey)) {
                throw new IllegalStateException("JWT signing keys or key identifier are invalid.");
            }
            return new RSAKey.Builder(publicKey).privateKey(privateKey).keyUse(KeyUse.SIGNATURE)
                    .algorithm(JWSAlgorithm.RS256).keyID(keyId).build();
        } catch (IOException | GeneralSecurityException | ClassCastException exception) {
            throw new IllegalStateException("JWT signing configuration is invalid or unavailable.", exception);
        }
    }

    @Bean
    JwtEncoder jwtEncoder(RSAKey key) {
        return new NimbusJwtEncoder(new ImmutableJWKSet<SecurityContext>(new JWKSet(key)));
    }

    @Bean
    JwtDecoder jwtDecoder(RSAKey key, AuthenticationSessionService sessions,
            @Value("${stockflow.auth.jwt.issuer}") String issuer,
            @Value("${stockflow.auth.jwt.audience}") String audience) {
        if (issuer.isBlank() || audience.isBlank()) {
            throw new IllegalStateException("JWT issuer and audience must be configured.");
        }
        final RSAPublicKey publicKey;
        try {
            publicKey = key.toRSAPublicKey();
        } catch (com.nimbusds.jose.JOSEException exception) {
            throw new IllegalStateException("JWT verification key is invalid.", exception);
        }
        return buildDecoder(publicKey, issuer, audience, sessionStateValidator(sessions));
    }

    static OAuth2TokenValidator<Jwt> sessionStateValidator(AuthenticationSessionService sessions) {
        return sessionStateValidator(sessions::isCurrent);
    }

    static OAuth2TokenValidator<Jwt> sessionStateValidator(SessionStateCheck sessions) {
        return jwt -> {
            try {
                UUID employeeId = UUID.fromString(jwt.getSubject());
                UUID sessionId = UUID.fromString(jwt.getClaimAsString("sid"));
                Long version = jwt.getClaim("authorization_version");
                boolean claimsValid = jwt.getId() != null && version != null && jwt.getExpiresAt() != null
                        && jwt.getIssuedAt() != null && jwt.getExpiresAt().isAfter(jwt.getIssuedAt())
                        && Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt()).compareTo(ACCESS_TOKEN_LIFETIME) <= 0;
                return claimsValid && sessions.isCurrent(sessionId, employeeId, version)
                        ? OAuth2TokenValidatorResult.success()
                        : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "JWT session is not current.", null));
            } catch (RuntimeException exception) {
                return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "JWT session claims are invalid.", null));
            }
        };
    }

    @FunctionalInterface
    interface SessionStateCheck {
        boolean isCurrent(UUID sessionId, UUID employeeId, long authorizationVersion);
    }

    static JwtDecoder buildDecoder(RSAPublicKey publicKey, String issuer, String audience,
            OAuth2TokenValidator<Jwt> sessionValidator) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(publicKey)
                .signatureAlgorithm(SignatureAlgorithm.RS256).build();
        OAuth2TokenValidator<Jwt> audienceValidator = jwt -> jwt.getAudience() != null && jwt.getAudience().contains(audience)
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "JWT audience is invalid.", null));
        decoder.setJwtValidator(new org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(issuer), new JwtTimestampValidator(Duration.ZERO),
                audienceValidator, sessionValidator));
        return decoder;
    }

    @Bean
    AccessTokenIssuer accessTokenIssuer(JwtEncoder encoder, Clock clock,
            @Value("${stockflow.auth.jwt.issuer}") String issuer,
            @Value("${stockflow.auth.jwt.audience}") String audience,
            @Value("${stockflow.auth.jwt.key-id}") String keyId) {
        return new AccessTokenIssuer(encoder, clock, issuer, audience, keyId);
    }

    private static byte[] readPem(Resource resource, String label) throws IOException {
        if (!resource.getURI().getScheme().equalsIgnoreCase("file")) {
            throw new IllegalStateException("JWT keys must be loaded from files outside application resources.");
        }
        if ("PRIVATE KEY".equals(label) && isInsideGitCheckout(Path.of(resource.getURI()))) {
            throw new IllegalStateException("JWT private keys must be stored outside the Git checkout.");
        }
        final String content;
        try (var input = resource.getInputStream()) {
            content = new String(input.readAllBytes(), StandardCharsets.US_ASCII);
        }
        String body = content.replace("-----BEGIN " + label + "-----", "")
                .replace("-----END " + label + "-----", "").replaceAll("\\s", "");
        return Base64.getDecoder().decode(body);
    }

    private static boolean isInsideGitCheckout(Path file) {
        Path normalized = file.toAbsolutePath().normalize();
        final Path codeSource;
        try {
            codeSource = Path.of(JwtKeyConfiguration.class.getProtectionDomain().getCodeSource()
                    .getLocation().toURI());
        } catch (java.net.URISyntaxException | java.nio.file.InvalidPathException invalid) {
            throw new IllegalStateException("Cannot determine the application code-source path for JWT key validation.", invalid);
        }
        for (Path origin : List.of(Path.of(System.getProperty("user.dir")), codeSource)) {
            Path current = origin.toAbsolutePath().normalize();
            while (current != null) {
                if (java.nio.file.Files.exists(current.resolve(".git"))) return normalized.startsWith(current);
                current = current.getParent();
            }
        }
        return false;
    }

    private static boolean matches(RSAPrivateKey privateKey, RSAPublicKey publicKey) throws GeneralSecurityException {
        byte[] challenge = "StockFlow JWT key-pair verification".getBytes(StandardCharsets.US_ASCII);
        var signer = java.security.Signature.getInstance("SHA256withRSA");
        signer.initSign(privateKey);
        signer.update(challenge);
        byte[] signature = signer.sign();
        var verifier = java.security.Signature.getInstance("SHA256withRSA");
        verifier.initVerify(publicKey);
        verifier.update(challenge);
        return verifier.verify(signature);
    }

    static final class AccessTokenIssuer {
        private final JwtEncoder encoder;
        private final Clock clock;
        private final String issuer;
        private final String audience;
        private final String keyId;

        AccessTokenIssuer(JwtEncoder encoder, Clock clock, String issuer, String audience, String keyId) {
            this.encoder = encoder;
            this.clock = clock;
            this.issuer = issuer;
            this.audience = audience;
            this.keyId = keyId;
        }

        String issue(UUID employeeId, UUID sessionId, long authorizationVersion) {
            Instant now = clock.instant();
            JwtClaimsSet claims = JwtClaimsSet.builder().issuer(issuer).audience(List.of(audience))
                    .subject(employeeId.toString()).issuedAt(now).expiresAt(now.plus(ACCESS_TOKEN_LIFETIME))
                    .id(UUID.randomUUID().toString()).claim("sid", sessionId.toString())
                    .claim("authorization_version", authorizationVersion).build();
            JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(keyId).build();
            return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        }
    }
}
