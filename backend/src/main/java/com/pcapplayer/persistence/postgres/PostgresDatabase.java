package com.pcapplayer.persistence.postgres;

import com.pcapplayer.configuration.AppConfig;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;

import java.util.logging.Logger;

/** The optional PostgreSQL database: a connection pool (HikariCP) whose schema is brought up to date (Flyway). */
public final class PostgresDatabase {

    private static final Logger LOG = Logger.getLogger(PostgresDatabase.class.getName());

    private PostgresDatabase() {
    }

    /** Opens the pool and applies the migrations under {@code db/migration}. */
    public static HikariDataSource open(AppConfig.Database database) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(database.url());
        config.setUsername(database.username());
        config.setPassword(database.password());
        config.setMaximumPoolSize(Math.max(4, database.poolSize()));
        config.setPoolName("catalog");
        HikariDataSource dataSource = new HikariDataSource(config);
        int applied = Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate().migrationsExecuted;
        LOG.info("PostgreSQL catalog at " + database.url() + (applied > 0 ? " (" + applied + " migrations applied)" : ""));
        return dataSource;
    }
}
