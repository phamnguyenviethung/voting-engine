package io.votee.platform.testing;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;

/**
 * Creates a throwaway database on the docker-compose PostgreSQL (or
 * VOTEE_TEST_ADMIN_JDBC_URL) and drops it when the JVM exits, mirroring the Go test helper.
 */
public final class DatabaseFixture {
    private static final String ADMIN_URL = env("VOTEE_TEST_ADMIN_JDBC_URL", "jdbc:postgresql://localhost:15432/postgres");
    private static final String USER = env("VOTEE_TEST_ADMIN_USER", "postgres");
    private static final String PASSWORD = env("VOTEE_TEST_ADMIN_PASSWORD", "postgres");

    private DatabaseFixture() {}

    /** Returns the JDBC URL of a new, empty database. */
    public static String create(String prefix) {
        String name = prefix + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        try (Connection c = DriverManager.getConnection(ADMIN_URL, USER, PASSWORD)) {
            c.createStatement().execute("CREATE DATABASE " + name);
        } catch (SQLException e) {
            throw new IllegalStateException("create test database (is `make infra-up` running?)", e);
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try (Connection c = DriverManager.getConnection(ADMIN_URL, USER, PASSWORD)) {
                c.createStatement().execute("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)");
            } catch (SQLException ignored) {
                // best effort
            }
        }));
        return ADMIN_URL.substring(0, ADMIN_URL.lastIndexOf('/') + 1) + name;
    }

    public static String user() {
        return USER;
    }

    public static String password() {
        return PASSWORD;
    }

    private static String env(String key, String fallback) {
        String v = System.getenv(key);
        return v == null || v.isBlank() ? fallback : v;
    }
}
