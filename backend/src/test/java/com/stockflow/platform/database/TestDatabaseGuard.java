package com.stockflow.platform.database;

import java.net.URI;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertiesPropertySource;

/** Refuses to boot an integration-test context unless it targets an explicitly approved local schema. */
public final class TestDatabaseGuard implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    private static final String TEST_DATABASE = "stockflow_test";
    private static final String TEST_USER = "stockflow_test";
    private static final String TEST_MIGRATOR = "stockflow_migrator";
    private static final String VERIFY_DATABASE = "stockflow_verify";
    private static final String VERIFY_USER = "stockflow_verify_runtime";
    private static final String VERIFY_MIGRATOR = "stockflow_verify_migrator";

    public TestDatabaseGuard() { }

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        ConfigurableEnvironment environment = context.getEnvironment();
        String target = environment.getProperty("stockflow.test.database", VERIFY_DATABASE);
        String database;
        String runtimeUser;
        String migrationUser;
        String requiredHost;
        if (TEST_DATABASE.equals(target)) {
            database = TEST_DATABASE;
            runtimeUser = TEST_USER;
            migrationUser = TEST_MIGRATOR;
            requiredHost = null;
        } else if (VERIFY_DATABASE.equals(target)) {
            database = VERIFY_DATABASE;
            runtimeUser = VERIFY_USER;
            migrationUser = VERIFY_MIGRATOR;
            requiredHost = "127.0.0.1";
        } else {
            throw new IllegalArgumentException("Refusing integration-test target; select stockflow_test or the explicit stockflow_verify target.");
        }

        if (VERIFY_DATABASE.equals(target)) {
            loadVerificationConfiguration(environment);
        }

        String url = environment.getProperty("spring.datasource.url", "");
        String username = environment.getProperty("spring.datasource.username", "");
        requireSafeTarget(url, username, database, runtimeUser, requiredHost);
        String flywayUrl = environment.getProperty("spring.flyway.url", url);
        String flywayUser = environment.getProperty("spring.flyway.user", migrationUser);
        requireSafeTarget(flywayUrl, flywayUser, database, migrationUser, requiredHost);

        if (VERIFY_DATABASE.equals(target)) {
            verifyConnectedIdentity(url, username, environment.getProperty("spring.datasource.password", ""),
                    database, runtimeUser);
            verifyConnectedIdentity(flywayUrl, flywayUser, environment.getProperty("spring.flyway.password", ""),
                    database, migrationUser);
        }
    }

    static void requireSafeTarget(String jdbcUrl, String username) {
        requireSafeTarget(jdbcUrl, username, TEST_DATABASE, TEST_USER, null);
    }

    static void requireSafeTarget(String jdbcUrl, String username, String expectedUser) {
        requireSafeTarget(jdbcUrl, username, TEST_DATABASE, expectedUser, null);
    }

    static void requireSafeTarget(String jdbcUrl, String username, String expectedDatabase,
            String expectedUser, String expectedHost) {
        try {
            if (jdbcUrl == null || !jdbcUrl.startsWith("jdbc:mysql://")) {
                throw new IllegalArgumentException("Integration tests require a MySQL JDBC URL.");
            }
            URI uri = URI.create(jdbcUrl.substring("jdbc:".length()));
            String host = uri.getHost();
            String database = uri.getPath() == null ? "" : uri.getPath().replaceFirst("^/", "");
            boolean allowedHost = expectedHost == null
                    ? ("127.0.0.1".equals(host) || "localhost".equals(host))
                    : expectedHost.equals(host);
            if (!(allowedHost
                    && uri.getPort() == 3306
                    && expectedDatabase.equals(database)
                    && uri.getUserInfo() == null
                    && expectedUser.equals(username))) {
                throw new IllegalArgumentException("Refusing integration-test database target; expected 127.0.0.1:3306/"
                        + expectedDatabase + " as " + expectedUser + ".");
            }
        } catch (IllegalArgumentException exception) {
            if (exception.getMessage() != null && exception.getMessage().startsWith("Refusing integration-test")) {
                throw exception;
            }
            throw new IllegalArgumentException("Refusing malformed integration-test database URL.", exception);
        }
    }

    static void requireConnectedIdentity(String database, int port, String username,
            String expectedDatabase, String expectedUser) {
        if (!expectedDatabase.equals(database) || port != 3306 || !expectedUser.equals(username)) {
            throw new IllegalStateException("Connected MySQL identity did not match the approved local verification target.");
        }
    }

    private static void verifyConnectedIdentity(String jdbcUrl, String username, String password,
            String expectedDatabase, String expectedUser) {
        if (password == null || password.isBlank()) {
            throw new IllegalStateException("Verification database credentials are missing from the secure local configuration.");
        }
        try (Connection connection = DriverManager.getConnection(jdbcUrl, username, password)) {
            connection.setReadOnly(true);
            try (Statement statement = connection.createStatement();
                    ResultSet result = statement.executeQuery(
                            "SELECT DATABASE(), @@port, SUBSTRING_INDEX(CURRENT_USER(), '@', 1)")) {
                if (!result.next()) {
                    throw new IllegalStateException("Could not verify connected MySQL identity.");
                }
                requireConnectedIdentity(result.getString(1), result.getInt(2), result.getString(3),
                        expectedDatabase, expectedUser);
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("Could not verify connected MySQL identity for the approved local verification target.", exception);
        }
    }

    private static void loadVerificationConfiguration(ConfigurableEnvironment environment) {
        Properties credentials = new Properties();
        try (InputStream input = Files.newInputStream(Path.of(".env.verify"))) {
            credentials.load(input);
        } catch (IOException exception) {
            throw new IllegalStateException("Explicit verification mode requires the protected backend/.env.verify configuration file.");
        }

        String url = credentials.getProperty("DB_VERIFY_URL", "");
        String runtimeUser = credentials.getProperty("DB_VERIFY_RUNTIME_USERNAME", "");
        String runtimePassword = credentials.getProperty("DB_VERIFY_RUNTIME_PASSWORD", "");
        String migrationUser = credentials.getProperty("DB_VERIFY_MIGRATION_USERNAME", "");
        String migrationPassword = credentials.getProperty("DB_VERIFY_MIGRATION_PASSWORD", "");
        if (url.isBlank() || runtimePassword.isBlank() || migrationPassword.isBlank()
                || !VERIFY_USER.equals(runtimeUser) || !VERIFY_MIGRATOR.equals(migrationUser)) {
            throw new IllegalStateException("Protected verification configuration is incomplete or uses unexpected accounts.");
        }

        Properties springProperties = new Properties();
        springProperties.setProperty("spring.datasource.url", url);
        springProperties.setProperty("spring.datasource.username", runtimeUser);
        springProperties.setProperty("spring.datasource.password", runtimePassword);
        springProperties.setProperty("spring.flyway.url", url);
        springProperties.setProperty("spring.flyway.user", migrationUser);
        springProperties.setProperty("spring.flyway.password", migrationPassword);
        environment.getPropertySources().addFirst(new PropertiesPropertySource("stockflowVerificationConfiguration", springProperties));
    }
}
