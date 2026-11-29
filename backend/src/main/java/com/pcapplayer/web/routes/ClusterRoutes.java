package com.pcapplayer.web.routes;

import com.pcapplayer.autotag.job.TagJobService;
import com.pcapplayer.cluster.ClusterForwarder;
import com.pcapplayer.cluster.ClusterNode;
import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.playback.BatchService;
import com.pcapplayer.playback.ReplayEngine;
import com.pcapplayer.uploadHandling.UploadService;
import com.pcapplayer.web.Http;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.BodyHandler;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;

/**
 * Calls between pods: another pod asks this one to act on a replay or a job that runs here, or for an upload it holds.
 * Accepted only with the cluster secret; the actions are the services' own, so errors come back as from the public
 * routes.
 */
public final class ClusterRoutes {

    record StopBody(String by) {
    }

    record SeekBody(long positionUs, String by) {
    }

    record UpcomingBody(Long currentSleepAfterMs, List<ReplayRoutes.ItemBody> items) {
    }

    private static final long BODY_LIMIT = 16L * 1024 * 1024;

    private ClusterRoutes() {
    }

    public static void mount(Router router, Http http, ReplayEngine engine, ClusterNode node, UploadService uploads, TagJobService jobs,
                             BatchService batches) {
        router.route("/internal/*").handler(context -> {
            if (secretMatches(context, node)) context.next();
            else Http.error(context, new ApiException(403, "FORBIDDEN", Map.of(), "Internal calls only"));
        });
        // streamed bodies first, before the JSON body handler
        router.post("/internal/tag-jobs/:id/files/:index").handler(context -> AutoTagRoutes.receiveHere(context, http, jobs));
        router.get("/internal/uploads/:id").handler(context -> {
            Path file = uploads.localPath(context.pathParam("id"));
            if (file == null) Http.error(context, ApiException.notFound("UPLOAD_EXPIRED", Map.of(), "Not on this pod"));
            else context.response().sendFile(file.toString());
        });
        router.route("/internal/*").handler(BodyHandler.create(false).setBodyLimit(BODY_LIMIT));
        router.post("/internal/tag-jobs/:id/start").handler(context -> http.blocking(context, () -> jobs.start(context.pathParam("id"))));
        router.post("/internal/tag-jobs/:id/cancel").handler(context -> http.blocking(context, () -> jobs.cancel(context.pathParam("id"))));
        BatchRoutes.mountInternal(router, http, batches);
        router.post("/internal/sessions/:id/stop").handler(context -> http.blockingVoid(context, () ->
                engine.stop(context.pathParam("id"), Http.body(context, StopBody.class).by())));
        router.post("/internal/sessions/:id/seek").handler(context -> http.blockingVoid(context, () -> {
            SeekBody body = Http.body(context, SeekBody.class);
            engine.seek(context.pathParam("id"), body.positionUs(), body.by());
        }));
        router.put("/internal/sessions/:id/upcoming").handler(context -> http.blocking(context, () -> {
            UpcomingBody body = Http.body(context, UpcomingBody.class);
            List<ReplayRoutes.ItemBody> items = body.items() == null ? List.of() : body.items();
            return engine.updateUpcoming(context.pathParam("id"), body.currentSleepAfterMs(), items.stream().map(ReplayRoutes.ItemBody::toRequest).toList());
        }));
    }

    /** Constant-time comparison, so the secret cannot be guessed from response times. */
    private static boolean secretMatches(RoutingContext context, ClusterNode node) {
        String given = context.request().getHeader(ClusterForwarder.SECRET_HEADER);
        if (given == null || node.secret() == null) return false;
        return MessageDigest.isEqual(given.getBytes(StandardCharsets.UTF_8), node.secret().getBytes(StandardCharsets.UTF_8));
    }
}
