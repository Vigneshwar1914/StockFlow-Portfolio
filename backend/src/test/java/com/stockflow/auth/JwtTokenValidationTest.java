package com.stockflow.auth;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.SecurityContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtTokenValidationTest {
    private static final String ISSUER = "https://stockflow.test";
    private static final String AUDIENCE = "stockflow-api";
    private final UUID employeeId = UUID.randomUUID();
    private final UUID sessionId = UUID.randomUUID();
    private KeyPair pair;
    private JwtEncoder encoder;
    private JwtDecoder decoder;

    @BeforeEach
    void setUp() throws Exception {
        pair = keyPair();
        encoder = encoder(pair);
        decoder = JwtKeyConfiguration.buildDecoder((RSAPublicKey) pair.getPublic(), ISSUER, AUDIENCE,
                JwtKeyConfiguration.sessionStateValidator((sid, employee, version) ->
                        sid.equals(sessionId) && employee.equals(employeeId) && version == 0));
    }

    @Test
    void acceptsCurrentRs256TokenWithExpectedClaims() {
        var jwt = decoder.decode(issue(pair, ISSUER, AUDIENCE, Instant.now(), Instant.now().plusSeconds(600), sessionId));
        assertThat(jwt.getSubject()).isEqualTo(employeeId.toString());
        assertThat(jwt.getId()).isNotBlank();
        assertThat(jwt.getClaimAsString("sid")).isEqualTo(sessionId.toString());
        assertThat(((Number) jwt.getClaim("authorization_version")).longValue()).isZero();
    }

    @Test
    void rejectsWrongIssuerAudienceSignatureAndExpiredTokens() throws Exception {
        Instant now = Instant.now();
        assertThatThrownBy(() -> decoder.decode(issue(pair, "https://wrong.test", AUDIENCE, now, now.plusSeconds(60), sessionId)))
                .isInstanceOf(JwtException.class);
        assertThatThrownBy(() -> decoder.decode(issue(pair, ISSUER, "other-api", now, now.plusSeconds(60), sessionId)))
                .isInstanceOf(JwtException.class);
        assertThatThrownBy(() -> decoder.decode(issue(keyPair(), ISSUER, AUDIENCE, now, now.plusSeconds(60), sessionId)))
                .isInstanceOf(JwtException.class);
        assertThatThrownBy(() -> decoder.decode(issueWithAlgorithm(pair, JWSAlgorithm.RS384, ISSUER, AUDIENCE,
                now, now.plusSeconds(60), sessionId))).isInstanceOf(JwtException.class);
        assertThatThrownBy(() -> decoder.decode(issue(pair, ISSUER, AUDIENCE, now.minusSeconds(120), now.minusSeconds(60), sessionId)))
                .isInstanceOf(JwtException.class);
        assertThatThrownBy(() -> decoder.decode(issue(pair, ISSUER, AUDIENCE, now, now.plusSeconds(601), sessionId)))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void rejectsTokensImmediatelyAfterExpiration() {
        Instant now = Instant.now();
        String token = issue(pair, ISSUER, AUDIENCE, now.minusSeconds(120), now.minusSeconds(5), sessionId);
        assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void rejectsJwtWithStaleOrMalformedServerSideSessionClaims() throws Exception {
        JwtDecoder staleDecoder = JwtKeyConfiguration.buildDecoder((RSAPublicKey) pair.getPublic(), ISSUER, AUDIENCE,
                JwtKeyConfiguration.sessionStateValidator((sid, employee, version) -> false));
        String token = issue(pair, ISSUER, AUDIENCE, Instant.now(), Instant.now().plusSeconds(120), sessionId);
        assertThatThrownBy(() -> staleDecoder.decode(token)).isInstanceOf(JwtException.class);

        String malformed = issue(pair, ISSUER, AUDIENCE, Instant.now(), Instant.now().plusSeconds(120), null);
        assertThatThrownBy(() -> decoder.decode(malformed)).isInstanceOf(JwtException.class);
    }

    private String issue(KeyPair signingPair, String issuer, String audience, Instant issuedAt, Instant expiresAt, UUID sid) {
        return issueWithAlgorithm(signingPair, JWSAlgorithm.RS256, issuer, audience, issuedAt, expiresAt, sid);
    }

    private String issueWithAlgorithm(KeyPair signingPair, JWSAlgorithm algorithm, String issuer, String audience,
            Instant issuedAt, Instant expiresAt, UUID sid) {
        JwtEncoder signingEncoder = encoder(signingPair, algorithm);
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder().issuer(issuer).audience(List.of(audience))
                .subject(employeeId.toString()).id(UUID.randomUUID().toString()).issuedAt(issuedAt).expiresAt(expiresAt)
                .claim("authorization_version", 0L);
        if (sid != null) claims.claim("sid", sid.toString());
        return signingEncoder.encode(JwtEncoderParameters.from(
                        JwsHeader.with(SignatureAlgorithm.valueOf(algorithm.getName())).build(), claims.build()))
                .getTokenValue();
    }

    private static JwtEncoder encoder(KeyPair pair) {
        return encoder(pair, JWSAlgorithm.RS256);
    }

    private static JwtEncoder encoder(KeyPair pair, JWSAlgorithm algorithm) {
        RSAKey key = new RSAKey.Builder((RSAPublicKey) pair.getPublic()).privateKey((RSAPrivateKey) pair.getPrivate())
                .algorithm(algorithm).keyID("test-key").build();
        return new org.springframework.security.oauth2.jwt.NimbusJwtEncoder(
                new ImmutableJWKSet<SecurityContext>(new JWKSet(key)));
    }

    private static KeyPair keyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }
}
