package com.pcapplayer.web.routes;

import com.pcapplayer.recordManagement.service.EventService;
import com.pcapplayer.web.Http;
import io.vertx.ext.web.Router;

/** Events: searching a time range for relevant records, and the saved events. */
public final class EventRoutes {

    private EventRoutes() {
    }

    public static void mount(Router router, Http http, EventService events) {
        router.post("/api/events/search").handler(context -> http.blocking(context, () ->
                events.search(Http.body(context, EventService.SearchRequest.class))));
        router.post("/api/events").handler(context -> http.blockingCreated(context, () ->
                events.create(Http.body(context, EventService.CreateRequest.class))));
        router.put("/api/events/:id").handler(context -> http.blocking(context, () ->
                events.update(context.pathParam("id"), Http.body(context, EventService.UpdateRequest.class))));
        router.delete("/api/events/:id").handler(context -> http.blockingVoid(context, () ->
                events.delete(context.pathParam("id"))));
    }
}
