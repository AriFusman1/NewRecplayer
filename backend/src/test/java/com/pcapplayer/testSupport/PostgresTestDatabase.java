package com.pcapplayer.testSupport;

import com.pcapplayer.configuration.AppConfig;
import com.pcapplayer.persistence.postgres.PostgresDatabase;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Assumptions;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One PostgreSQL container (Testcontainers) for the whole test run, and a fresh, migrated database per call so tests
 * do not see each other's rows. Tests calling {@link #fresh} are skipped when Docker is not available.
 */
public final class PostgresTestDatabase {

    private static final String IMAGE = "postgres:16.4-alpine";
    private static final AtomicInteger NEXT = new AtomicInteger();
    private static PostgreSQLContainer<?> container;

    private PostgresTestDatabase() {
    }

    /** A new empty database with the application's schema; close the returned pool when done. */
    public static synchronized HikariDataSource fresh() {
        Assumptions.assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "Docker is not available: PostgreSQL tests skipped");

        if (container == null) {
            container = new PostgreSQLContainer<>(IMAGE);
            container.start(); // stopped by Testcontainers' reaper when the JVM exits
        }
        String name = "catalog_" + NEXT.incrementAndGet();

        try (Connection admin = DriverManager.getConnection(container.getJdbcUrl(), container.getUsername(), container.getPassword());
             Statement statement = admin.createStatement()) {
            statement.execute("create database " + name);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        String url = container.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + name + "$1");
        return PostgresDatabase.open(new AppConfig.Database(url, container.getUsername(), container.getPassword(), 6));
    }
}
