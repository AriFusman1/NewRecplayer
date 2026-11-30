package com.pcapplayer.cluster;

import com.fasterxml.jackson.databind.JsonNode;
import com.pcapplayer.common.Json;
import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.playback.ReplayFailure;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Sends an action to the pod that runs a replay: an internal HTTP call to its address, carrying the cluster secret.
 * The other pod's answer comes back as is: its errors (for example SEEK_NOT_PLAYING) reach the user unchanged.
 */
public class ClusterForwarder {

    /** The header internal calls carry the cluster secret in. */
    public static final String SECRET_HEADER = "X-Cluster-Secret";
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private final ClusterNode node;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

    public ClusterForwarder(ClusterNode node) {
        this.node = node;
    }

    /**
     * POSTs (or PUTs) {@code body} to {@code path} on {@code pod}.
     *
     * @return the answer's JSON, or null for an empty answer
     * @throws ApiException the other pod's error, or SESSION_NOT_FOUND when the pod is gone
     */
    public JsonNode send(String pod, String method, String path, Object body) {
        String address = node.addressOf(pod);
        if (address == null) throw new ReplayFailure("SESSION_NOT_FOUND", Map.of(), "The pod running this replay is gone");
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://" + address + path))
                .timeout(TIMEOUT)
                .header("content-type", "application/json")
                .header(SECRET_HEADER, node.secret())
                .method(method, HttpRequest.BodyPublishers.ofString(Json.string(body)))
                .build();
        HttpResponse<String> response;

        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new ReplayFailure("SESSION_NOT_FOUND", ReplayFailure.reason(e), "Cannot reach the pod running this replay: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ReplayFailure("SESSION_NOT_FOUND", Map.of(), "Interrupted");
        }
        JsonNode answer = response.body() == null || response.body().isBlank() ? null : read(response.body());
        if (response.statusCode() / 100 == 2) return answer;
        String code = answer != null && answer.hasNonNull("code") ? answer.get("code").asText() : "FORWARD_FAILED";
        String message = answer != null && answer.hasNonNull("message") ? answer.get("message").asText() : "The other pod refused";
        Map<String, Object> params = new LinkedHashMap<>();
        if (answer != null && answer.has("params")) params.putAll(Json.MAPPER.convertValue(answer.get("params"), Map.class));
        throw new ApiException(response.statusCode(), code, params, message);
    }

    private static JsonNode read(String text) {
        try {
            return Json.MAPPER.readTree(text);
        } catch (IOException e) {
            return null;
        }
    }
}
