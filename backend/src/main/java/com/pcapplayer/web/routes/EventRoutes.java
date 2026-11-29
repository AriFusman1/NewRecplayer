package com.pcapplayer.web.routes;

import com.pcapplayer.recordManagement.model.EventTarget;
import com.pcapplayer.recordManagement.service.EventService;
import com.pcapplayer.recordManagement.service.EventSuggestionService;
import com.pcapplayer.web.Http;
import io.vertx.ext.web.Router;

import java.util.Map;

/** Events: searching a time range for relevant records, suggestions, and the saved events. */
public final class EventRoutes {

    /** Record id → where it was played. */
    record TargetsBody(Map<String, EventTarget> targets) {
    }

    private EventRoutes() {
    }

    public static void mount(Router router, Http http, EventService events, EventSuggestionService suggestions) {
        router.post("/api/events/search").handler(context -> http.blocking(context, () ->
                events.search(Http.body(context, EventService.SearchRequest.class))));
        router.post("/api/events/suggestions").handler(context -> http.blocking(context, () ->
                suggestions.suggest(Http.body(context, EventSuggestionService.SuggestRequest.class))));
        router.post("/api/events").handler(context -> http.blockingCreated(context, () ->
                events.create(Http.body(context, EventService.CreateRequest.class))));
        router.put("/api/events/:id").handler(context -> http.blocking(context, () ->
                events.update(context.pathParam("id"), Http.body(context, EventService.UpdateRequest.class))));
        router.put("/api/events/:id/targets").handler(context -> http.blocking(context, () ->
                events.saveTargets(context.pathParam("id"), Http.body(context, TargetsBody.class).targets())));
        router.delete("/api/events/:id").handler(context -> http.blockingVoid(context, () ->
                events.delete(context.pathParam("id"))));
    }
}
