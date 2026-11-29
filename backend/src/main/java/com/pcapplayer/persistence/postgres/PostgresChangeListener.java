package com.pcapplayer.persistence.postgres;

import org.postgresql.PGConnection;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Brings other pods' catalog writes into this pod: listens on {@link PostgresDocumentStore#CHANNEL} and calls
 * {@code onChange} when a notification arrives, and at least every {@link #POLL_MS} anyway (a notification sent while
 * the connection was down is not lost). Every {@link #FULL_CHECK_MS} the next refresh compares every row. A lost
 * connection is reopened after a pause.
 */
public final class PostgresChangeListener {

    private static final Logger LOG = Logger.getLogger(PostgresChangeListener.class.getName());
    static final int POLL_MS = 2000;
    static final long FULL_CHECK_MS = TimeUnit.MINUTES.toMillis(1);
    private static final long RECONNECT_PAUSE_MS = 3000;

    private final DataSource dataSource;
    private final PostgresDocumentStore store;
    private final Runnable onChange;
    private volatile boolean running = true;
    private Thread thread;

    /** @param onChange applies the changes (the repository's refresh) and tells the viewers; called on the listener thread */
    public PostgresChangeListener(DataSource dataSource, PostgresDocumentStore store, Runnable onChange) {
        this.dataSource = dataSource;
        this.store = store;
        this.onChange = onChange;
    }

    public void start() {
        thread = new Thread(this::run, "catalog-changes");
        thread.setDaemon(true);
        thread.start();
    }

    public void stop() {
        running = false;
        if (thread != null) thread.interrupt();
    }

    private void run() {
        long nextFullCheck = System.currentTimeMillis() + FULL_CHECK_MS;

        while (running) {
            try (Connection connection = dataSource.getConnection()) {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("LISTEN " + PostgresDocumentStore.CHANNEL);
                }
                PGConnection listening = connection.unwrap(PGConnection.class);

                while (running) {
                    // returns at the first notification, or after POLL_MS: either way, look for changes
                    listening.getNotifications(POLL_MS);

                    if (System.currentTimeMillis() >= nextFullCheck) {
                        store.requestFullCheck();
                        nextFullCheck = System.currentTimeMillis() + FULL_CHECK_MS;
                    }
                    refresh();
                }
            } catch (SQLException e) {
                if (!running) return;
                LOG.log(Level.WARNING, "Catalog change listener lost its connection; retrying", e);
                pause();
            }
        }
    }

    private void refresh() {
        try {
            onChange.run();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Applying catalog changes failed", e);
        }
    }

    private void pause() {
        try {
            Thread.sleep(RECONNECT_PAUSE_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }
}
