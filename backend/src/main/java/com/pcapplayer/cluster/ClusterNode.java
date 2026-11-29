package com.pcapplayer.cluster;

import javax.sql.DataSource;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * This pod in a cluster of pods sharing one database.
 * <ul>
 *   <li>Registers itself in {@code pods} with the address other pods reach it at, and beats every
 *       {@link #HEARTBEAT_MS}. A pod whose heartbeat is older than {@link #DEAD_AFTER_SECONDS} is dead.</li>
 *   <li>Every {@link #JANITOR_MS} it deletes the slots, targets and live sessions of dead pods (their replays
 *       ended with them) and forgets pods dead for a long time.</li>
 *   <li>Holds the cluster's shared secret for internal calls between pods (made by the first pod).</li>
 * </ul>
 */
public class ClusterNode {

    private static final Logger LOG = Logger.getLogger(ClusterNode.class.getName());
    static final long HEARTBEAT_MS = 5_000;
    static final long JANITOR_MS = 10_000;
    /** A pod is dead when its heartbeat is older than this. */
    public static final int DEAD_AFTER_SECONDS = 30;
    /** SQL condition: the pod in column {@code pod} is alive. */
    static final String ALIVE = "pod in (select id from pods where heartbeat > now() - make_interval(secs => " + DEAD_AFTER_SECONDS + "))";

    private final DataSource dataSource;
    private final String podId;
    private final String address;
    private final Map<String, String> addressCache = new ConcurrentHashMap<>();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "cluster-heartbeat");
        thread.setDaemon(true);
        return thread;
    });
    private String secret;

    /**
     * @param podId   unique per pod (the pod name and port)
     * @param address host:port the other pods use to reach this one
     */
    public ClusterNode(DataSource dataSource, String podId, String address) {
        this.dataSource = dataSource;
        this.podId = podId;
        this.address = address;
    }

    public String podId() {
        return podId;
    }

    public String address() {
        return address;
    }

    DataSource dataSource() {
        return dataSource;
    }

    /** The secret internal calls between pods carry. */
    public String secret() {
        return secret;
    }

    /** Registers this pod, loads the shared secret and starts the heartbeat and the janitor. */
    public void start() throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            execute(connection, "insert into pods (id, address) values (?, ?) on conflict (id) do update set address = excluded.address, "
                    + "started_at = now(), heartbeat = now()", podId, address);
            // a restarted pod with the same id: what it held before is gone
            execute(connection, "delete from replay_slots where pod = ?", podId);
            execute(connection, "delete from replay_targets where pod = ?", podId);
            execute(connection, "delete from live_sessions where pod = ?", podId);
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            execute(connection, "insert into cluster_secret (id, secret) values (1, ?) on conflict (id) do nothing", HexFormat.of().formatHex(random));

            try (PreparedStatement statement = connection.prepareStatement("select secret from cluster_secret where id = 1");
                 ResultSet rows = statement.executeQuery()) {
                rows.next();
                secret = rows.getString(1);
            }
        }
        timer.scheduleWithFixedDelay(this::beat, HEARTBEAT_MS, HEARTBEAT_MS, TimeUnit.MILLISECONDS);
        timer.scheduleWithFixedDelay(this::cleanUp, JANITOR_MS, JANITOR_MS, TimeUnit.MILLISECONDS);
        LOG.info("Cluster pod " + podId + " at " + address);
    }

    /** Leaves the cluster (shutdown): this pod's rows go at once instead of after the dead timeout. */
    public void stop() {
        stopQuietly(timer);

        try (Connection connection = dataSource.getConnection()) {
            execute(connection, "delete from replay_slots where pod = ?", podId);
            execute(connection, "delete from replay_targets where pod = ?", podId);
            execute(connection, "delete from live_sessions where pod = ?", podId);
            execute(connection, "delete from uploads where pod = ?", podId);
            execute(connection, "delete from batch_runs where pod = ?", podId);
            execute(connection, "delete from pods where id = ?", podId);
        } catch (SQLException e) {
            LOG.log(Level.WARNING, "Could not leave the cluster cleanly", e);
        }
    }

    /** Heartbeat now (tests; also called on the timer). */
    void beat() {
        try (Connection connection = dataSource.getConnection()) {
            execute(connection, "update pods set heartbeat = now(), address = ? where id = ?", address, podId);
        } catch (SQLException e) {
            LOG.log(Level.WARNING, "Cluster heartbeat failed", e);
        }
    }

    /** Deletes what dead pods left behind. */
    void cleanUp() {
        try (Connection connection = dataSource.getConnection()) {
            execute(connection, "delete from replay_slots where not " + ALIVE);
            execute(connection, "delete from replay_targets where not " + ALIVE);
            execute(connection, "delete from live_sessions where not " + ALIVE);
            execute(connection, "delete from uploads where not " + ALIVE);
            execute(connection, "delete from batch_runs where not " + ALIVE);
            execute(connection, "delete from pods where heartbeat < now() - interval '1 day'");
        } catch (SQLException e) {
            LOG.log(Level.WARNING, "Cluster clean-up failed", e);
        }
    }

    /** The address of a living pod, or null. */
    public String addressOf(String pod) {
        if (pod.equals(podId)) return address;

        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("select address from pods where id = ? and heartbeat > now() - make_interval(secs => "
                     + DEAD_AFTER_SECONDS + ")")) {
            statement.setString(1, pod);

            try (ResultSet rows = statement.executeQuery()) {
                String found = rows.next() ? rows.getString(1) : null;
                if (found != null) addressCache.put(pod, found);
                return found;
            }
        } catch (SQLException e) {
            LOG.log(Level.WARNING, "Cannot look up pod " + pod, e);
            return addressCache.get(pod);
        }
    }

    /** Lets a timer finish the run in progress (a database call cut off midway only logs noise), then stops it. */
    static void stopQuietly(ScheduledExecutorService timer) {
        timer.shutdown();

        try {
            if (!timer.awaitTermination(2, TimeUnit.SECONDS)) timer.shutdownNow();
        } catch (InterruptedException e) {
            timer.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    static void execute(Connection connection, String sql, Object... params) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) statement.setObject(i + 1, params[i]);
            statement.execute();
        }
    }
}
