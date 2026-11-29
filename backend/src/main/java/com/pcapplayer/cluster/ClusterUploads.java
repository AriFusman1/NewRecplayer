package com.pcapplayer.cluster;

import com.fasterxml.jackson.databind.JsonNode;
import com.pcapplayer.common.Json;
import com.pcapplayer.pcapProcessing.summary.CaptureSummary;
import com.pcapplayer.uploadHandling.UploadService;
import com.pcapplayer.uploadHandling.UploadSharing;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Uploads across pods: each new upload is listed in {@code uploads} with the pod holding the file. A pod asked to save
 * an upload it does not have streams the file from that pod ({@code GET /internal/uploads/{id}}).
 */
public class ClusterUploads implements UploadSharing {

    private static final Logger LOG = Logger.getLogger(ClusterUploads.class.getName());
    /** A big capture over the pod network takes a while. */
    private static final Duration TRANSFER_TIMEOUT = Duration.ofMinutes(10);

    private final ClusterNode node;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public ClusterUploads(ClusterNode node) {
        this.node = node;
    }

    @Override
    public void registered(UploadService.Upload upload) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("originalName", upload.originalName());
        meta.put("size", upload.size());
        meta.put("sha256", upload.sha256());
        meta.put("summary", upload.summary());
        meta.put("uploadedBy", upload.uploadedBy());
        meta.put("createdAtMs", upload.createdAtMs());

        try (Connection connection = node.dataSource().getConnection()) {
            ClusterNode.execute(connection, "insert into uploads (id, pod, meta) values (?, ?, ?) on conflict (id) do update set pod = excluded.pod, "
                    + "meta = excluded.meta", upload.id(), node.podId(), Json.string(meta));
        } catch (SQLException e) {
            LOG.log(Level.WARNING, "Cannot list upload " + upload.id() + " for the other pods (only this pod can save it)", e);
        }
    }

    @Override
    public UploadService.Upload fetch(String id, Path target) {
        String pod;
        String meta;

        try (Connection connection = node.dataSource().getConnection();
             PreparedStatement statement = connection.prepareStatement("select pod, meta from uploads where id = ? and " + ClusterNode.ALIVE)) {
            statement.setString(1, id);

            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                pod = rows.getString(1);
                meta = rows.getString(2);
            }
        } catch (SQLException e) {
            LOG.log(Level.WARNING, "Cannot look up upload " + id, e);
            return null;
        }
        String address = pod.equals(node.podId()) ? null : node.addressOf(pod);
        if (address == null) return null;
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://" + address + "/internal/uploads/" + id))
                .timeout(TRANSFER_TIMEOUT).header(ClusterForwarder.SECRET_HEADER, node.secret()).GET().build();

        try {
            HttpResponse<Path> response = client.send(request, HttpResponse.BodyHandlers.ofFile(target));
            if (response.statusCode() != 200) return null;
            JsonNode fields = Json.MAPPER.readTree(meta);
            return new UploadService.Upload(id, target, fields.get("originalName").asText(), Files.size(target), fields.get("sha256").asText(),
                    Json.MAPPER.treeToValue(fields.get("summary"), CaptureSummary.class), fields.get("uploadedBy").asText(),
                    fields.get("createdAtMs").asLong());
        } catch (IOException e) {
            LOG.log(Level.WARNING, "Cannot fetch upload " + id + " from pod " + pod, e);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    @Override
    public void removed(String id) {
        try (Connection connection = node.dataSource().getConnection()) {
            ClusterNode.execute(connection, "delete from uploads where id = ?", id);
        } catch (SQLException e) {
            LOG.log(Level.WARNING, "Cannot unlist upload " + id + " (it goes when its pod stops)", e);
        }
    }
}
