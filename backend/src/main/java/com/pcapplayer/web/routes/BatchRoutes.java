package com.pcapplayer.web.routes;

import com.pcapplayer.playback.BatchService;
import com.pcapplayer.web.Http;
import io.vertx.ext.web.Router;

import java.util.List;

/** "Play in batches": start a run, list runs (all pods), read one, Stop all. */
public final class BatchRoutes {

    /**
     * @param batchSize   records per batch (default: the replay limit)
     * @param spreadPorts give each record of a batch its own port when targets repeat
     */
    record StartBody(List<ReplayRoutes.ItemBody> items, Integer batchSize, Boolean spreadPorts, String name, String startedBy, Double speed) {
    }

    record StopBody(String by) {
    }

    private BatchRoutes() {
    }

    public static void mount(Router router, Http http, BatchService batches) {
        router.post("/api/batches").handler(context -> http.blockingCreated(context, () -> {
            StartBody body = Http.body(context, StartBody.class);
            List<ReplayRoutes.ItemBody> items = body.items() == null ? List.of() : body.items();
            return batches.start(new BatchService.StartRequest(items.stream().map(ReplayRoutes.ItemBody::toRequest).toList(),
                    body.batchSize(), body.spreadPorts(), body.name(), body.startedBy(), body.speed()));
        }));
        router.get("/api/batches").handler(context -> http.blocking(context, batches::views));
        router.get("/api/batches/:id").handler(context -> http.blocking(context, () -> batches.get(context.pathParam("id"))));
        router.post("/api/batches/:id/stop").handler(context -> http.blockingVoid(context, () ->
                batches.stop(context.pathParam("id"), Http.body(context, StopBody.class).by())));
    }

    /** The pod running a run, asked by another pod. */
    static void mountInternal(Router router, Http http, BatchService batches) {
        router.post("/internal/batches/:id/stop").handler(context -> http.blockingVoid(context, () ->
                batches.stopHere(context.pathParam("id"), Http.body(context, StopBody.class).by())));
    }
}
