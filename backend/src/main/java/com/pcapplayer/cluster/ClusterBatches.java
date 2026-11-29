package com.pcapplayer.cluster;

import com.pcapplayer.common.Json;
import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.playback.BatchSharing;
import com.pcapplayer.playback.model.BatchView;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import static com.pcapplayer.cluster.ClusterNode.execute;

/**
 * Batch runs shared between pods through the {@code batch_runs} table: each pod writes its own runs' views as they
 * change, reads the living pods' runs, and sends Stop all to the pod running a run. A pod's runs go when it leaves
 * or dies ({@link ClusterNode}'s clean-up).
 */
public class ClusterBatches implements BatchSharing {

    private static final Logger LOG = Logger.getLogger(ClusterBatches.class.getName());

    private final ClusterNode node;
    private final ClusterForwarder forwarder;

    public ClusterBatches(ClusterNode node, ClusterForwarder forwarder) {
        this.node = node;
        this.forwarder = forwarder;
    }

    @Override
    public void publish(BatchView view) {
        try (Connection connection = node.dataSource().getConnection()) {
            execute(connection, "insert into batch_runs (id, pod, view, updated) values (?, ?, ?, now()) "
                    + "on conflict (id) do update set view = excluded.view, updated = now()", view.id(), node.podId(),
                    Json.string(view.withPod(node.podId())));
        } catch (SQLException e) {
            LOG.log(Level.WARNING, "Cannot publish batch run " + view.id(), e);
        }
    }

    @Override
    public void forget(String id) {
        try (Connection connection = node.dataSource().getConnection()) {
            execute(connection, "delete from batch_runs where id = ? and pod = ?", id, node.podId());
        } catch (SQLException e) {
            LOG.log(Level.WARNING, "Cannot forget batch run " + id, e);
        }
    }

    @Override
    public List<BatchView> remote() {
        return query("select view from batch_runs where pod <> ? and " + ClusterNode.ALIVE, node.podId());
    }

    @Override
    public BatchView remote(String id) {
        List<BatchView> found = query("select view from batch_runs where id = ? and pod <> ? and " + ClusterNode.ALIVE, id, node.podId());
        return found.isEmpty() ? null : found.get(0);
    }

    @Override
    public void stopRemote(String id, String by) {
        BatchView view = remote(id);
        if (view == null) throw ApiException.notFound("BATCH_NOT_FOUND", Map.of("id", id), "No such batch run");
        forwarder.send(view.pod(), "POST", "/internal/batches/" + id + "/stop", Map.of("by", by == null ? "" : by));
    }

    private List<BatchView> query(String sql, Object... params) {
        List<BatchView> views = new ArrayList<>();

        try (Connection connection = node.dataSource().getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) statement.setObject(i + 1, params[i]);

            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) views.add(Json.MAPPER.readValue(rows.getString(1), BatchView.class));
            }
        } catch (SQLException | IOException e) {
            LOG.log(Level.WARNING, "Cannot read other pods' batch runs", e);
        }
        return views;
    }
}
