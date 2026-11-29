package com.pcapplayer.cluster;

import com.fasterxml.jackson.databind.JsonNode;
import com.pcapplayer.autotag.job.JobCluster;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Jobs across pods: which pods are alive, where they are, and requests sent to them. */
public class ClusterJobs implements JobCluster {

    private static final Logger LOG = Logger.getLogger(ClusterJobs.class.getName());

    private final ClusterNode node;
    private final ClusterForwarder forwarder;

    public ClusterJobs(ClusterNode node, ClusterForwarder forwarder) {
        this.node = node;
        this.forwarder = forwarder;
    }

    @Override
    public String podId() {
        return node.podId();
    }

    @Override
    public boolean alive(String pod) {
        if (pod.equals(node.podId())) return true;

        try (Connection connection = node.dataSource().getConnection();
             PreparedStatement statement = connection.prepareStatement("select 1 from pods where id = ? and heartbeat > now() - make_interval(secs => "
                     + ClusterNode.DEAD_AFTER_SECONDS + ")")) {
            statement.setString(1, pod);

            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        } catch (SQLException e) {
            LOG.log(Level.WARNING, "Cannot check pod " + pod, e);
            return true; // unknown: do not fail its jobs
        }
    }

    @Override
    public String addressOf(String pod) {
        return node.addressOf(pod);
    }

    @Override
    public String secret() {
        return node.secret();
    }

    @Override
    public JsonNode forward(String pod, String method, String path, Object body) {
        return forwarder.send(pod, method, path, body);
    }
}
