package com.pcapplayer.playback;

import com.pcapplayer.common.Strings;
import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.playback.model.BatchView;
import com.pcapplayer.playback.model.HistoryEntry;
import com.pcapplayer.playback.model.ItemRequest;
import com.pcapplayer.playback.model.SessionView;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * "Play in batches": more records than can play at once, played as "Play together" groups of up to {@code batchSize},
 * one group after another (the next starts when every record of the current one has ended).
 * <ul>
 *   <li>A batch that cannot start because the replay limit is reached or a target is busy waits and tries again
 *       (up to {@link Settings#waitForSlotsMs}); any other error fails that batch's records and the run goes on.</li>
 *   <li>Stop all stops the current batch and skips the rest.</li>
 *   <li>Each record's result (COMPLETED, FAILED with its code, STOPPED) comes from its replay's end, so a script can
 *       wait for the run and read what happened ({@code tools/pcap_play.py}).</li>
 * </ul>
 * A run plays on the pod that started it; {@link BatchSharing} shows it on the other pods and forwards Stop all.
 * Finished runs are kept for {@link Settings#keepFinishedMs} (at most {@link Settings#maxKept}).
 */
public class BatchService {

    private static final Logger LOG = Logger.getLogger(BatchService.class.getName());
    private static final Set<String> WAIT_AND_RETRY = Set.of("ACTIVE_LIMIT", "TARGET_BUSY");
    private static final long RETRY_MS = 500;
    private static final long CHECK_MS = 1000;
    /** A replay that is gone from the engine without its end being reported is counted lost after this. */
    private static final long LOST_AFTER_MS = 3000;

    /**
     * @param waitForSlotsMs how long a batch waits for free slots / targets before its records fail
     * @param keepFinishedMs finished runs stay listed this long
     * @param maxKept        at most this many finished runs are kept
     */
    public record Settings(long waitForSlotsMs, long keepFinishedMs, int maxKept) {

        public static Settings defaults() {
            return new Settings(TimeUnit.MINUTES.toMillis(10), TimeUnit.HOURS.toMillis(1), 50);
        }
    }

    /**
     * @param batchSize   records per batch (default: the replay limit)
     * @param spreadPorts give each record of a batch its own port when targets repeat (default no)
     * @param name        shown in Now Playing and History (default "Batch run")
     * @param speed       for every record (default 1 = as recorded)
     */
    public record StartRequest(List<ItemRequest> items, Integer batchSize, Boolean spreadPorts, String name, String startedBy, Double speed) {
    }

    private final ReplayEngine engine;
    private final Function<String, String> recordNames;
    private final BatchSharing sharing;
    private final Settings settings;
    private final Clock clock;
    private final Map<String, BatchRun> runs = new ConcurrentHashMap<>();
    /** Session id → its run, while it plays. */
    private final Map<String, BatchRun> bySession = new ConcurrentHashMap<>();
    /** Held while a batch starts and its sessions are registered, so an item that ends at once is not missed. */
    private final Object starting = new Object();
    private final ExecutorService runners = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "batch-run");
        thread.setDaemon(true);
        return thread;
    });

    /** @param recordNames record id → name, for records not started yet */
    public BatchService(ReplayEngine engine, Function<String, String> recordNames, BatchSharing sharing, Settings settings, Clock clock) {
        this.engine = engine;
        this.recordNames = recordNames;
        this.sharing = sharing;
        this.settings = settings;
        this.clock = clock;
        engine.onItemFinished(this::itemFinished);
    }

    /**
     * Starts a run; the first batch starts right away (or waits for slots).
     *
     * @throws ApiException EMPTY_BATCH, INVALID_BATCH_SIZE (400), INVALID_SPEED, INVALID_TARGET (spreading ran out of ports)
     */
    public BatchView start(StartRequest request) {
        List<ItemRequest> items = request.items() == null ? List.of() : request.items();
        if (items.isEmpty()) throw ApiException.badRequest("EMPTY_BATCH", "Nothing to play");
        int max = engine.maxActiveReplays();
        int size = request.batchSize() == null ? max : request.batchSize();

        if (size < 1 || size > max) {
            throw new ApiException(400, "INVALID_BATCH_SIZE", Map.of("max", max), "A batch holds 1 to " + max + " records");
        }
        double speed = request.speed() == null ? 1 : request.speed();
        ReplayEngine.requireSpeed(speed);
        List<List<ItemRequest>> batches = BatchPlan.split(items, size);
        if (Boolean.TRUE.equals(request.spreadPorts())) batches = batches.stream().map(BatchPlan::spreadPorts).toList();
        String name = Strings.blankToNull(request.name()) == null ? "Batch run" : request.name().trim();
        BatchRun run = new BatchRun(name, request.startedBy(), clock.millis(), size, speed, batches, this::nameOf);
        prune();
        runs.put(run.id, run);
        publish(run);
        runners.execute(() -> play(run));
        return run.view();
    }

    /** Every run (this pod's and the others'), newest first. */
    public List<BatchView> views() {
        List<BatchView> views = new ArrayList<>();
        runs.values().forEach(run -> views.add(run.view()));
        views.addAll(sharing.remote());
        views.sort(Comparator.comparingLong(BatchView::startedAtMs).reversed());
        return views;
    }

    public BatchView get(String id) {
        BatchRun run = runs.get(id);
        if (run != null) return run.view();
        BatchView remote = sharing.remote(id);
        if (remote == null) throw notFound(id);
        return remote;
    }

    /** Stop all, wherever the run plays. */
    public void stop(String id, String by) {
        if (runs.containsKey(id)) {
            stopHere(id, by);
        } else {
            sharing.stopRemote(id, by);
        }
    }

    /** Stops a run of this pod: its playing batch is stopped, the batches after it never start. */
    public void stopHere(String id, String by) {
        BatchRun run = runs.get(id);
        if (run == null) throw notFound(id);
        if (!run.requestStop(by)) return;

        for (int batch = 0; batch < run.batches.size(); batch++) {
            for (String sessionId : run.playingSessions(batch)) stopQuietly(sessionId, by);
        }
        publish(run);
    }

    /** True while some run of this pod plays. */
    public boolean anyRunning() {
        return runs.values().stream().anyMatch(BatchRun::running);
    }

    static ApiException notFound(String id) {
        return ApiException.notFound("BATCH_NOT_FOUND", Map.of("id", id), "No such batch run");
    }

    // ------------------------------------------------------------------ the runner

    private void play(BatchRun run) {
        try {
            for (int batch = 0; batch < run.batches.size() && !run.stopRequested(); batch++) {
                if (startBatch(run, batch)) awaitBatch(run, batch);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Batch run " + run.id + " failed", e);
        } finally {
            run.end(clock.millis());
            publish(run);
        }
    }

    /** Starts one batch, waiting while the replay limit or a target is in the way; false when its records failed. */
    private boolean startBatch(BatchRun run, int batch) throws InterruptedException {
        List<ItemRequest> requests = run.batches.get(batch);
        long deadline = clock.millis() + settings.waitForSlotsMs();

        while (!run.stopRequested()) {
            try {
                synchronized (starting) {
                    List<SessionView> views = requests.size() == 1
                            ? List.of(engine.start(requests, false, null, run.startedBy, run.speed))
                            : engine.startGroup(requests, run.startedBy, run.speed);
                    views.forEach(view -> bySession.put(view.id(), run));
                    run.started(batch, views);
                }
                publish(run);
                return true;
            } catch (ReplayFailure failure) {
                if (!WAIT_AND_RETRY.contains(failure.code()) || clock.millis() >= deadline) {
                    run.failed(batch, failure);
                    publish(run);
                    return false;
                }
                run.waiting(batch, failure.code());
                publish(run);
                run.await(RETRY_MS);
            }
        }
        return false;
    }

    /** Waits until every record of the batch has ended (a replay gone without telling counts as failed). */
    private void awaitBatch(BatchRun run, int batch) throws InterruptedException {
        long goneSince = -1;

        while (!run.batchEnded(batch)) {
            run.await(CHECK_MS);
            List<String> playing = run.playingSessions(batch);
            boolean anyHere = playing.stream().anyMatch(engine::runsHere);

            if (anyHere || playing.isEmpty()) {
                goneSince = -1;
            } else if (goneSince < 0) {
                goneSince = clock.millis();
            } else if (clock.millis() - goneSince > LOST_AFTER_MS) {
                playing.forEach(sessionId -> {
                    run.lost(sessionId);
                    bySession.remove(sessionId);
                });
            }
        }
    }

    private void itemFinished(HistoryEntry entry) {
        if (entry.sessionId() == null) return;
        BatchRun run;

        synchronized (starting) {
            run = bySession.remove(entry.sessionId());
        }
        if (run != null && run.finished(entry)) publish(run);
    }

    private void stopQuietly(String sessionId, String by) {
        try {
            engine.stop(sessionId, by);
        } catch (RuntimeException e) {
            LOG.log(Level.FINE, "Batch stop: session " + sessionId + " already ended", e);
        }
    }

    private void publish(BatchRun run) {
        try {
            sharing.publish(run.view());
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Cannot publish batch run " + run.id, e);
        }
    }

    /** Forgets finished runs older than the keep time, and the oldest beyond the maximum. */
    private void prune() {
        long now = clock.millis();
        List<BatchRun> finished = runs.values().stream().filter(run -> !run.running())
                .sorted(Comparator.comparingLong(BatchRun::endedAtMsOrZero).reversed()).toList();

        for (int i = 0; i < finished.size(); i++) {
            BatchRun run = finished.get(i);

            if (i >= settings.maxKept() || now - run.endedAtMsOrZero() > settings.keepFinishedMs()) {
                runs.remove(run.id);
                sharing.forget(run.id);
            }
        }
    }

    private String nameOf(String recordId) {
        String name = recordNames.apply(recordId);
        return name == null ? recordId : name;
    }

    /** Stops every run of this pod (shutdown). */
    public void shutdown(String by) {
        runs.keySet().forEach(id -> stopHere(id, by));
        runners.shutdown();
    }
}
