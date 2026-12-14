package com.stockflow.auth;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.DefaultResourceLoader;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtSigningConfigurationTest {
    @Test
    void enablingJwtWithoutExternalSigningConfigurationFailsStartup() {
        new ApplicationContextRunner()
                .withUserConfiguration(JwtKeyConfiguration.class)
                .withPropertyValues("stockflow.auth.jwt.enabled=true")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void mismatchedSigningAndVerificationKeysFailClosed() throws Exception {
        Path directory = Files.createTempDirectory("stockflow-mismatched-jwt-keys-");
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair signing = generator.generateKeyPair();
            KeyPair verification = generator.generateKeyPair();
            Path privateKey = directory.resolve("private.pem");
            Path publicKey = directory.resolve("public.pem");
            Files.writeString(privateKey, pem("PRIVATE KEY", signing.getPrivate().getEncoded()), StandardCharsets.US_ASCII);
            Files.writeString(publicKey, pem("PUBLIC KEY", verification.getPublic().getEncoded()), StandardCharsets.US_ASCII);

            assertThatThrownBy(() -> new JwtKeyConfiguration().stockFlowRsaKey(new DefaultResourceLoader(),
                    privateKey.toUri().toString(), publicKey.toUri().toString(), "test-key"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("matching RSA pair");
        } finally {
            try (var files = Files.list(directory)) {
                files.forEach(file -> {
                    try { Files.deleteIfExists(file); } catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
                });
            }
            Files.deleteIfExists(directory);
        }
    }

    @Test
    void blankIssuerAndAudienceFailClosed() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        RSAKey key = new RSAKey.Builder((RSAPublicKey) pair.getPublic()).privateKey((RSAPrivateKey) pair.getPrivate())
                .keyUse(KeyUse.SIGNATURE).algorithm(JWSAlgorithm.RS256).keyID("test-key").build();

        assertThatThrownBy(() -> new JwtKeyConfiguration().jwtDecoder(key, null, " ", "stockflow"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("issuer and audience");
        assertThatThrownBy(() -> new JwtKeyConfiguration().jwtDecoder(key, null, "https://stockflow.test", ""))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("issuer and audience");
    }

    private static String pem(String label, byte[] encoded) {
        return "-----BEGIN " + label + "-----\n" + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(encoded)
                + "\n-----END " + label + "-----\n";
    }
}
