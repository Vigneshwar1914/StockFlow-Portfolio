package com.stockflow;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;

class ProductionProfileConfigurationTest {
    private static final String PRODUCTION_JDBC_URL = "jdbc:mysql://${MYSQL_FQDN}:3306/${DB_NAME}"
            + "?useUnicode=true&characterEncoding=utf8&serverTimezone=UTC"
            + "&sslMode=REQUIRED&allowPublicKeyRetrieval=false";

    @Test
    void productionProfileRequiresExternalDatabaseAndJwtKeysAndUsesSameOriginHttps() throws Exception {
        var sources = new YamlPropertySourceLoader().load("production", new ClassPathResource("application-production.yml"));
        var properties = sources.getFirst();

        assertThat(properties.getProperty("server.address")).isEqualTo("127.0.0.1");
        assertThat(properties.getProperty("server.port")).isEqualTo(8080);
        assertThat(properties.getProperty("server.forward-headers-strategy")).isEqualTo("framework");
        assertThat(properties.getProperty("management.server.address")).isEqualTo("127.0.0.1");
        assertThat(properties.getProperty("spring.datasource.url")).isEqualTo(PRODUCTION_JDBC_URL);
        assertThat(properties.getProperty("spring.datasource.username")).isEqualTo("${DB_RUNTIME_USERNAME}");
        assertThat(properties.getProperty("spring.datasource.password")).isEqualTo("${DB_RUNTIME_PASSWORD}");
        assertThat(properties.getProperty("spring.datasource.hikari.data-source-properties.sslMode"))
                .isEqualTo("REQUIRED");
        assertThat(properties.getProperty("spring.datasource.hikari.data-source-properties.allowPublicKeyRetrieval"))
                .isEqualTo(false);
        assertThat(properties.getProperty("spring.datasource.hikari.data-source-properties.trustCertificateKeyStoreUrl"))
                .isNull();
        assertThat(properties.getProperty("spring.datasource.hikari.data-source-properties.trustCertificateKeyStorePassword"))
                .isNull();
        assertThat(properties.getProperty("spring.flyway.url")).isEqualTo(PRODUCTION_JDBC_URL);
        assertThat(properties.getProperty("spring.flyway.user")).isEqualTo("${DB_MIGRATION_USERNAME}");
        assertThat(properties.getProperty("spring.flyway.password")).isEqualTo("${DB_MIGRATION_PASSWORD}");
        assertThat(properties.getProperty("spring.flyway.enabled")).isEqualTo(true);
        assertThat(properties.getProperty("spring.flyway.validate-on-migrate")).isEqualTo(true);
        assertThat(properties.getProperty("spring.flyway.clean-disabled")).isEqualTo(true);
        assertThat(properties.getProperty("spring.flyway.baseline-on-migrate")).isEqualTo(false);
        assertThat(properties.getProperty("spring.jpa.hibernate.ddl-auto")).isEqualTo("validate");
        assertThat(properties.getProperty("stockflow.auth.jwt.enabled")).isEqualTo(true);
        assertThat(properties.getProperty("stockflow.auth.jwt.private-key-location"))
                .isEqualTo("${STOCKFLOW_JWT_PRIVATE_KEY_LOCATION}");
        assertThat(properties.getProperty("stockflow.auth.refresh-cookie.secure")).isEqualTo(true);
        assertThat(properties.getProperty("stockflow.auth.refresh-cookie.same-site")).isEqualTo("Strict");
        assertThat(properties.getProperty("stockflow.auth.allowed-origins"))
                .isEqualTo("https://stockflow.is-cod.in");
        assertThat(properties.getProperty("stockflow.mail.frontend-base-url"))
                .isEqualTo("${STOCKFLOW_FRONTEND_BASE_URL}");
        assertThat(properties.getProperty("spring.datasource.hikari.maximum-pool-size"))
                .isEqualTo("${DB_POOL_MAX_SIZE:4}");
        assertThat(properties.getProperty("spring.datasource.hikari.minimum-idle"))
                .isEqualTo("${DB_POOL_MIN_IDLE:1}");
        assertThat(properties.getProperty("server.tomcat.threads.max"))
                .isEqualTo("${SERVER_TOMCAT_THREADS_MAX:12}");
        assertThat(properties.getProperty("server.tomcat.max-connections"))
                .isEqualTo("${SERVER_TOMCAT_MAX_CONNECTIONS:64}");
        assertThat(properties.getProperty("stockflow.security.max-request-body-bytes")).isEqualTo(1048576);
    }
}
