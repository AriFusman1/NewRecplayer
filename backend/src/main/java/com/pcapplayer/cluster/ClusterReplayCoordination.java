package com.pcapplayer.cluster;

import com.pcapplayer.playback.ReplayCoordination;
import com.pcapplayer.playback.ReplayFailure;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The replay limit and the targets in use, shared by every pod through the database. Taking slots and reserving a
 * target each run in a transaction holding an advisory lock, so two pods starting at the same moment can never get
 * past the limit or onto the same target together. Rows of dead pods do not count.
 */
public class ClusterReplayCoordination implements ReplayCoordination {

    private static final Logger LOG = Logger.getLogger(ClusterReplayCoordination.class.getName());
    private static final long SLOTS_LOCK = 0x50_43_41_50_53_4C_4FL;   // "PCAPSLO"
    private static final long TARGETS_LOCK = 0x50_43_41_50_54_47_54L; // "PCAPTGT"
    /** The cluster-wide count is read at most this often (the live view asks five times a second). */
    private static final long COUNT_CACHE_MS = 500;

    private static final long RELEASE_WAIT_SECONDS = 5;

    private final ClusterNode node;
    /** Gives back slots and targets on a thread no stop interrupts. */
    private final ExecutorService releases = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "cluster-release");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicInteger cachedCount = new AtomicInteger();
    private final AtomicLong countedAt = new AtomicLong();

    public ClusterReplayCoordination(ClusterNode node) {
        this.node = node;
    }

    @Override
    public List<String> takeSlots(int count, int max) {
        return inLockedTransaction(SLOTS_LOCK, connection -> {
            int active = countAlive(connection);
            int free = Math.max(0, max - active);

            if (count > free) {
                throw new ReplayFailure("ACTIVE_LIMIT", Map.of("free", free, "requested", count, "max", max),
                        "There are " + free + " free slots in the cluster and you tried to start " + count);
            }
            List<String> tokens = new ArrayList<>();

            try (PreparedStatement statement = connection.prepareStatement("insert into replay_slots (token, pod) values (?, ?)")) {
                for (int i = 0; i < count; i++) {
                    String token = UUID.randomUUID().toString();
                    statement.setString(1, token);
                    statement.setString(2, node.podId());
                    statement.addBatch();
                    tokens.add(token);
                }
                statement.executeBatch();
            }
            cachedCount.set(active + count);
            countedAt.set(System.currentTimeMillis());
            return tokens;
        });
    }

    @Override
    public void releaseSlots(List<String> tokens) {
        giveBack(() -> {
            try (Connection connection = node.dataSource().getConnection();
                 PreparedStatement statement = connection.prepareStatement("delete from replay_slots where token = ?")) {
                for (String token : tokens) {
                    statement.setString(1, token);
                    statement.addBatch();
                }
                statement.executeBatch();
                countedAt.set(0);
            }
        });
    }

    @Override
    public int activeCount() {
        if (System.currentTimeMillis() - countedAt.get() < COUNT_CACHE_MS) return cachedCount.get();

        try (Connection connection = node.dataSource().getConnection()) {
            cachedCount.set(countAlive(connection));
            countedAt.set(System.currentTimeMillis());
        } catch (SQLException e) {
            LOG.log(Level.WARNING, "Cannot count the cluster's replays", e);
        }
        return cachedCount.get();
    }

    private static int countAlive(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("select count(*) from replay_slots where " + ClusterNode.ALIVE);
             ResultSet rows = statement.executeQuery()) {
            rows.next();
            return rows.getInt(1);
        }
    }

    @Override
    public void acquireTarget(String targetKey, String sessionId, String startedBy) {
        inLockedTransaction(TARGETS_LOCK, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("select session_id, started_by from replay_targets where target_key = ? and "
                    + ClusterNode.ALIVE)) {
                statement.setString(1, targetKey);

                try (ResultSet rows = statement.executeQuery()) {
                    if (rows.next() && !rows.getString(1).equals(sessionId)) {
                        String by = String.valueOf(rows.getString(2));
                        throw new ReplayFailure("TARGET_BUSY", Map.of("target", targetKey, "by", by),
                                targetKey + " is already in use by a replay started by " + by);
                    }
                }
            }
            ClusterNode.execute(connection, "insert into replay_targets (target_key, session_id, pod, started_by) values (?, ?, ?, ?) "
                    + "on conflict (target_key) do update set session_id = excluded.session_id, pod = excluded.pod, started_by = excluded.started_by",
                    targetKey, sessionId, node.podId(), startedBy);
            return null;
        });
    }

    @Override
    public void releaseTarget(String targetKey, String sessionId) {
        update("delete from replay_targets where target_key = ? and session_id = ?", targetKey, sessionId);
    }

    @Override
    public void releaseSession(String sessionId) {
        update("delete from replay_targets where session_id = ?", sessionId);
    }

    private void update(String sql, Object... params) {
        giveBack(() -> {
            try (Connection connection = node.dataSource().getConnection()) {
                ClusterNode.execute(connection, sql, params);
            }
        });
    }

    /** Database work that gives something back. */
    @FunctionalInterface
    private interface Release {
        void run() throws SQLException;
    }

    /**
     * Gives back slots or targets on {@link #releases}, waiting for it without being interruptible: the caller is
     * usually a replay thread that a stop interrupts, possibly in the middle of the call, and what it holds must still
     * come back (else it would stay until this pod dies).
     */
    private void giveBack(Release release) {
        Future<?> done = releases.submit(() -> {
            try {
                release.run();
            } catch (SQLException e) {
                LOG.log(Level.WARNING, "Could not give back a replay slot or target (it expires with this pod)", e);
            }
        });
        boolean interrupted = false;

        while (true) {
            try {
                done.get(RELEASE_WAIT_SECONDS, TimeUnit.SECONDS);
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            } catch (ExecutionException | TimeoutException e) {
                break;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    /** Work done in one transaction that holds an advisory lock. */
    @FunctionalInterface
    private interface LockedWork<T> {
        T run(Connection connection) throws SQLException;
    }

    private <T> T inLockedTransaction(long lock, LockedWork<T> work) {
        try (Connection connection = node.dataSource().getConnection()) {
            connection.setAutoCommit(false);

            try {
                ClusterNode.execute(connection, "select pg_advisory_xact_lock(?)", lock);
                T result = work.run(connection);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new ReplayFailure("START_FAILED", ReplayFailure.reason(e), "The cluster database is not reachable: " + e.getMessage());
        }
    }
}
