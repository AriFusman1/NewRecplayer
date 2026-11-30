package com.pcapplayer.web.routes;

import com.pcapplayer.recordManagement.model.EventTarget;
import com.pcapplayer.recordManagement.service.EventService;
import com.pcapplayer.recordManagement.service.EventSuggestionService;
import com.pcapplayer.recordManagement.service.SensorTimelineService;
import com.pcapplayer.sensorTimeline.ArchiveTimelineService;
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

    /**
     * @param timeline        the sensors timeline over the catalog's recordings
     * @param archiveTimeline the sensors timeline over the archive's server folders
     */
    public static void mount(Router router, Http http, EventService events, EventSuggestionService suggestions,
                             SensorTimelineService timeline, ArchiveTimelineService archiveTimeline) {
        router.post("/api/archive-timeline").handler(context -> http.blocking(context, () ->
                archiveTimeline.timeline(Http.body(context, ArchiveTimelineService.TimelineRequest.class))));
        router.post("/api/archive-timeline/messages").handler(context -> http.blocking(context, () ->
                archiveTimeline.messages(Http.body(context, ArchiveTimelineService.TimelineRequest.class))));
        router.post("/api/archive-timeline/cut").handler(context -> http.blockingCreated(context, () ->
                archiveTimeline.cut(Http.body(context, ArchiveTimelineService.CutRequest.class))));
        router.post("/api/sensor-timeline").handler(context -> http.blocking(context, () ->
                timeline.timeline(Http.body(context, SensorTimelineService.TimelineRequest.class))));
        router.post("/api/sensor-timeline/messages").handler(context -> http.blocking(context, () ->
                timeline.messages(Http.body(context, SensorTimelineService.TimelineRequest.class))));
        router.post("/api/sensor-timeline/cut").handler(context -> http.blockingCreated(context, () ->
                timeline.cut(Http.body(context, SensorTimelineService.CutRequest.class))));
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
