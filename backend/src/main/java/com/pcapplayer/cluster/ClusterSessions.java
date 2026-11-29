package com.pcapplayer.cluster;

import com.fasterxml.jackson.databind.JsonNode;
import com.pcapplayer.common.Json;
import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.playback.ReplayEngine;
import com.pcapplayer.playback.ReplayFailure;
import com.pcapplayer.playback.SessionControl;
import com.pcapplayer.playback.model.ItemRequest;
import com.pcapplayer.playback.model.ReplayListener;
import com.pcapplayer.playback.model.SessionView;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Running replays of every pod.
 * <ul>
 *   <li>Every {@link #SYNC_MS}, this pod writes the views of its running replays to {@code live_sessions} (and removes
 *       the ended ones) and reads the other living pods' rows. When they change, the live view is told.</li>
 *   <li>{@link #views()} is this pod's replays (live) plus the others' (at most {@link #SYNC_MS} old).</li>
 *   <li>Stop, jump and editing a playlist go to the engine when the replay runs here, else to its pod
 *       ({@link ClusterForwarder}).</li>
 * </ul>
 */
public class ClusterSessions implements SessionControl {

    private static final Logger LOG = Logger.getLogger(ClusterSessions.class.getName());
    static final long SYNC_MS = 500;

    /** A replay of another pod, as last read. */
    private record Remote(String pod, String json, SessionView view) {
    }

    private final ClusterNode node;
    private final ReplayEngine engine;
    private final ReplayListener listener;
    private final ClusterForwarder forwarder;
    private final Set<String> published = new HashSet<>();
    private volatile Map<String, Remote> remote = Map.of();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "cluster-sessions");
        thread.setDaemon(true);
        return thread;
    });

    /** @param listener told when the other pods' replays change (the live view) */
    public ClusterSessions(ClusterNode node, ReplayEngine engine, ReplayListener listener, ClusterForwarder forwarder) {
        this.node = node;
        this.engine = engine;
        this.listener = listener;
        this.forwarder = forwarder;
    }

    public void start() {
        timer.scheduleWithFixedDelay(this::sync, SYNC_MS, SYNC_MS, TimeUnit.MILLISECONDS);
    }

    public void stop() {
        ClusterNode.stopQuietly(timer);
    }

    /** Publishes this pod's replays and reads the others' (also called on the timer). */
    void sync() {
        try (Connection connection = node.dataSource().getConnection()) {
            publish(connection);
            pull(connection);
        } catch (SQLException | RuntimeException e) {
            LOG.log(Level.WARNING, "Syncing running replays with the cluster failed", e);
        }
    }

    private void publish(Connection connection) throws SQLException {
        List<SessionView> mine = engine.views();
        Set<String> now = new HashSet<>();

        try (PreparedStatement upsert = connection.prepareStatement("insert into live_sessions (session_id, pod, view, updated) values (?, ?, ?, now()) "
                + "on conflict (session_id) do update set view = excluded.view, updated = now()")) {
            for (SessionView view : mine) {
                upsert.setString(1, view.id());
                upsert.setString(2, node.podId());
                upsert.setString(3, Json.string(view));
                upsert.addBatch();
                now.add(view.id());
            }
            if (!mine.isEmpty()) upsert.executeBatch();
        }
        Set<String> ended = new HashSet<>(published);
        ended.removeAll(now);

        if (!ended.isEmpty()) {
            try (PreparedStatement delete = connection.prepareStatement("delete from live_sessions where session_id = ? and pod = ?")) {
                for (String id : ended) {
                    delete.setString(1, id);
                    delete.setString(2, node.podId());
                    delete.addBatch();
                }
                delete.executeBatch();
            }
        }
        published.clear();
        published.addAll(now);
    }

    private void pull(Connection connection) throws SQLException {
        Map<String, Remote> read = new LinkedHashMap<>();

        try (PreparedStatement statement = connection.prepareStatement("select session_id, pod, view from live_sessions where pod <> ? and "
                + ClusterNode.ALIVE)) {
            statement.setString(1, node.podId());

            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    String json = rows.getString(3);
                    Remote known = remote.get(rows.getString(1));
                    read.put(rows.getString(1), known != null && known.json().equals(json) ? known
                            : new Remote(rows.getString(2), json, parse(json)));
                }
            }
        }
        // an unchanged row keeps its Remote object, so "changed" is: another set of replays, or a new object
        Map<String, Remote> before = remote;
        boolean changed = read.size() != before.size()
                || read.entrySet().stream().anyMatch(entry -> before.get(entry.getKey()) != entry.getValue());
        remote = read;
        if (changed) listener.sessionsChanged();
    }

    private static SessionView parse(String json) {
        try {
            return Json.MAPPER.readValue(json, SessionView.class);
        } catch (IOException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ SessionControl

    @Override
    public List<SessionView> views() {
        List<SessionView> all = new ArrayList<>(engine.views());
        remote.values().stream().map(Remote::view).filter(view -> view != null).forEach(all::add);
        all.sort(Comparator.comparingLong(SessionView::startedAtMs));
        return all;
    }

    @Override
    public void stop(String sessionId, String requestedBy) {
        if (engine.runsHere(sessionId)) engine.stop(sessionId, requestedBy);
        else toOwner(sessionId, "POST", "/internal/sessions/" + sessionId + "/stop", Map.of("by", String.valueOf(requestedBy)));
    }

    @Override
    public void seek(String sessionId, long positionUs, String requestedBy) {
        if (engine.runsHere(sessionId)) {
            engine.seek(sessionId, positionUs, requestedBy);
            return;
        }
        toOwner(sessionId, "POST", "/internal/sessions/" + sessionId + "/seek", Map.of("positionUs", positionUs, "by", String.valueOf(requestedBy)));
    }

    @Override
    public SessionView updateUpcoming(String sessionId, Long currentSleepAfterMs, List<ItemRequest> upcoming) {
        if (engine.runsHere(sessionId)) return engine.updateUpcoming(sessionId, currentSleepAfterMs, upcoming);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("currentSleepAfterMs", currentSleepAfterMs);
        body.put("items", upcoming.stream().map(item -> Map.of("recordId", item.recordId(), "host", item.target().host() == null ? "" : item.target().host(),
                "port", item.target().port(), "sleepAfterMs", item.sleepAfterMs())).toList());
        JsonNode answer = toOwner(sessionId, "PUT", "/internal/sessions/" + sessionId + "/upcoming", body);
        return answer == null ? null : Json.MAPPER.convertValue(answer, SessionView.class);
    }

    /**
     * Sends an action to the pod running a replay of another pod. A replay started less than {@link #SYNC_MS} ago may
     * not be listed yet: then every other living pod is asked in turn, and the one running it answers.
     */
    private JsonNode toOwner(String sessionId, String method, String path, Object body) {
        String owner = ownerOf(sessionId);
        if (owner != null) return forwarder.send(owner, method, path, body);

        for (String pod : otherLivingPods()) {
            try {
                return forwarder.send(pod, method, path, body);
            } catch (ApiException e) { // includes ReplayFailure
                if (!"SESSION_NOT_FOUND".equals(e.code())) throw e;
            }
        }
        throw new ReplayFailure("SESSION_NOT_FOUND", Map.of(), "No such running replay");
    }

    /** The pod listed as running a replay, or null when it is not listed (yet). */
    private String ownerOf(String sessionId) {
        Remote known = remote.get(sessionId);
        if (known != null) return known.pod();

        try (Connection connection = node.dataSource().getConnection();
             PreparedStatement statement = connection.prepareStatement("select pod from live_sessions where session_id = ?")) {
            statement.setString(1, sessionId);

            try (ResultSet rows = statement.executeQuery()) {
                if (rows.next()) return rows.getString(1);
            }
        } catch (SQLException e) {
            LOG.log(Level.WARNING, "Cannot look up the pod of replay " + sessionId, e);
        }
        return null;
    }

    private List<String> otherLivingPods() {
        List<String> pods = new ArrayList<>();

        try (Connection connection = node.dataSource().getConnection();
             PreparedStatement statement = connection.prepareStatement("select id from pods where id <> ? and heartbeat > now() - make_interval(secs => "
                     + ClusterNode.DEAD_AFTER_SECONDS + ")")) {
            statement.setString(1, node.podId());

            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) pods.add(rows.getString(1));
            }
        } catch (SQLException e) {
            LOG.log(Level.WARNING, "Cannot list the other pods", e);
        }
        return pods;
    }

    @Override
    public int active() {
        return engine.activeReplays();
    }

    @Override
    public int max() {
        return engine.maxActiveReplays();
    }

    @Override
    public boolean anyRunningHere() {
        return engine.anyRunning() || !remote.isEmpty();
    }
}
