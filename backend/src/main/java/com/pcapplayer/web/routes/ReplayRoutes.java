package com.pcapplayer.web.routes;

import com.pcapplayer.common.Strings;
import com.pcapplayer.playback.ReplayEngine;
import com.pcapplayer.playback.SessionControl;
import com.pcapplayer.playback.model.ItemRequest;
import com.pcapplayer.playback.model.Target;
import com.pcapplayer.web.Http;
import io.vertx.ext.web.Router;

import java.util.List;

/** Start / stop / edit running sessions (a single replay is a one-item session). */
public final class ReplayRoutes {

    /** One record and where to play it. */
    record ItemBody(String recordId, String host, int port, long sleepAfterMs) {
        ItemRequest toRequest() {
            return new ItemRequest(recordId, new Target(Strings.blankToNull(host), port), sleepAfterMs);
        }
    }

    /**
     * @param playlistName optional: the saved playlist being played, so History can show and filter by it
     * @param speed        optional: recorded time played per real time; missing = 1 (as recorded)
     */
    record StartBody(List<ItemBody> items, boolean playlist, String playlistName, String startedBy, Double speed) {
    }

    record GroupBody(List<ItemBody> items, String startedBy, Double speed) {
    }

    record StopBody(String by) {
    }

    record SeekBody(long positionUs, String by) {
    }

    record UpcomingBody(Long currentSleepAfterMs, List<ItemBody> items) {
    }

    private ReplayRoutes() {
    }

    /** Not given = as recorded. */
    private static double speedOf(Double speed) {
        return speed == null ? 1 : speed;
    }

    private static List<ItemRequest> toRequests(List<ItemBody> items) {
        return items == null ? List.of() : items.stream().map(ItemBody::toRequest).toList();
    }

    /** @param sessions running replays of every pod (with one pod, the engine's) */
    public static void mount(Router router, Http http, ReplayEngine engine, SessionControl sessions) {
        router.get("/api/sessions").handler(context -> http.blocking(context, sessions::views));

        router.post("/api/sessions").handler(context -> http.blockingCreated(context, () -> {
            StartBody body = Http.body(context, StartBody.class);
            return engine.start(toRequests(body.items()), body.playlist(), Strings.blankToNull(body.playlistName()), body.startedBy(),
                    speedOf(body.speed()));
        }));
        // "Play together": up to 10 single replays started at once, all or nothing
        router.post("/api/sessions/group").handler(context -> http.blockingCreated(context, () -> {
            GroupBody body = Http.body(context, GroupBody.class);
            return engine.startGroup(toRequests(body.items()), body.startedBy(), speedOf(body.speed()));
        }));
        router.post("/api/sessions/:id/stop").handler(context -> http.blockingVoid(context, () ->
                sessions.stop(context.pathParam("id"), Http.body(context, StopBody.class).by())));

        router.post("/api/sessions/:id/seek").handler(context -> http.blockingVoid(context, () -> {
            SeekBody body = Http.body(context, SeekBody.class);
            sessions.seek(context.pathParam("id"), body.positionUs(), body.by());
        }));

        router.put("/api/sessions/:id/upcoming").handler(context -> http.blocking(context, () -> {
            UpcomingBody body = Http.body(context, UpcomingBody.class);
            return sessions.updateUpcoming(context.pathParam("id"), body.currentSleepAfterMs(), toRequests(body.items()));
        }));
    }
}
