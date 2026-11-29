package com.pcapplayer.playback;

import com.pcapplayer.pcapProcessing.script.EConnectionMode;
import com.pcapplayer.playback.model.HistoryEntry;
import com.pcapplayer.playback.model.ScriptSource;
import com.pcapplayer.playback.model.SessionView;
import com.pcapplayer.playback.model.TimeFix;
import com.pcapplayer.playback.transport.TcpConnectTransport;
import com.pcapplayer.playback.transport.TcpKeepTryingTransport;
import com.pcapplayer.playback.transport.TcpListenTransport;
import com.pcapplayer.playback.transport.Transport;
import com.pcapplayer.playback.transport.UdpSendTransport;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Runs one or more items in order on its own thread. A single replay is a session with one item;
 * a playlist has several, with a sleep after each. Upcoming items can be edited while it runs; the
 * current item is locked. Stop ends the whole session.
 */
public class ReplaySession implements Runnable {

    private static final int MAX_LOG = 50;

    /** The sleep between items is taken in slices this long, so edits to its length apply at once. */
    private static final long SLEEP_SLICE_MS = 100;

    final String id = UUID.randomUUID().toString();
    final boolean playlist;
    /** Name of the saved playlist this session plays, if any; shown and filtered on in History. */
    final String playlistName;
    final String startedBy;
    final long startedAtMs = System.currentTimeMillis();

    private final ReplayEngine engine;

    /** Guards {@link #items}, {@link #current}, {@link #version} and {@link #log}. */
    private final ReentrantLock lock = new ReentrantLock();
    private final double speed;
    private final List<SessionItem> items;
    private int current = -1;
    private int version;
    private final ArrayDeque<SessionView.LogLine> log = new ArrayDeque<>();

    private final AtomicReference<EItemState> state = new AtomicReference<>(EItemState.PREPARING);
    private final AtomicLong sleepUntilMs = new AtomicLong();
    private final AtomicReference<ItemProgress> progress = new AtomicReference<>();
    private final AtomicReference<ScriptSource.Prepared> prepared = new AtomicReference<>();
    private final AtomicReference<Control> control = new AtomicReference<>(new Control());
    private final AtomicReference<String> stoppedBy = new AtomicReference<>();

    /** The first item's lock and (for TCP_CLIENT, already bound) transport, taken by the engine up front. */
    private String firstLockKey;
    private Transport firstTransport;

    /** Set when started together with other records ("Play together"). */
    private ReplayGroup group;
    /** How the first item ended (session thread only); the group needs it if that was before the start. */
    private Outcome firstOutcome;
    /** Set when the group ends this member before the start (timeout, or another member failed). */
    private final AtomicReference<ReplayFailure> groupAbort = new AtomicReference<>();

    /** While waiting for the group, re-check stop, disconnects and the start signal this often. */
    private static final long GROUP_WAIT_SLICE_MS = 20;

    ReplaySession(ReplayEngine engine, boolean playlist, String playlistName, String startedBy, List<SessionItem> items) {
        this(engine, playlist, playlistName, startedBy, items, 1);
    }

    /** @param speed recorded time played per real time (1 = as recorded); pauses between playlist items are not sped up */
    ReplaySession(ReplayEngine engine, boolean playlist, String playlistName, String startedBy, List<SessionItem> items,
                  double speed) {
        this.speed = speed;
        this.playlistName = playlist ? playlistName : null;
        this.engine = engine;
        this.playlist = playlist;
        this.startedBy = startedBy;
        this.items = new ArrayList<>(items);
    }

    void preAcquired(String lockKey, Transport transport) {
        this.firstLockKey = lockKey;
        this.firstTransport = transport;
    }

    /** Undoes {@link #preAcquired} for a session that will not be started after all. */
    void releasePreAcquired() {
        if (firstTransport != null) firstTransport.close();
        engine.release(firstLockKey, this);
        firstLockKey = null;
        firstTransport = null;
    }

    private <T> T locked(Supplier<T> work) {
        lock.lock();

        try {
            return work.get();
        } finally {
            lock.unlock();
        }
    }

    private void locked(Runnable work) {
        locked(() -> {
            work.run();
            return null;
        });
    }

    private boolean stopRequested() {
        return stoppedBy.get() != null;
    }

    void joinGroup(ReplayGroup replayGroup) {
        this.group = replayGroup;
    }

    SessionItem firstItem() {
        return locked(() -> items.get(0));
    }

    // ------------------------------------------------------------------ control from other threads

    void stop(String requestedBy) {
        stoppedBy.compareAndSet(null, requestedBy == null ? "" : requestedBy);
        control.get().stop(requestedBy);
    }

    /**
     * Jumps the item being played to {@code positionUs} from its range start.
     *
     * @throws ReplayFailure SEEK_NOT_PLAYING if nothing is playing right now (connecting, waiting, sleeping)
     */
    void seek(long positionUs, String requestedBy) {
        ItemProgress ip = progress.get();

        if (state.get() != EItemState.PLAYING || ip == null) {
            throw new ReplayFailure("SEEK_NOT_PLAYING", Map.of(), "Jumping is possible only while playing");
        }
        long targetNanos = Math.max(0, Math.min(TimeUnit.MICROSECONDS.toNanos(positionUs), ip.durationNanos()));
        double targetSeconds = targetNanos / (double) TimeUnit.SECONDS.toNanos(1);
        log("info", "LOG_SEEK", Map.of("by", requestedBy == null ? "" : requestedBy,
                "to", String.format(Locale.ROOT, "%.1f", targetSeconds)));
        control.get().seek(targetNanos);
    }

    /**
     * Replaces everything after the current item.
     *
     * @param currentSleepAfterMs new sleep after the current item, or null to keep it
     */
    void replaceUpcoming(Long currentSleepAfterMs, List<SessionItem> upcoming) {
        locked(() -> {
            int keep = Math.max(current + 1, 0);
            while (items.size() > keep) items.remove(items.size() - 1);
            items.addAll(upcoming);
            if (currentSleepAfterMs != null && current >= 0) items.get(current).sleepAfterMs.set(currentSleepAfterMs);
            version++;
        });
    }

    SessionView view() {
        return locked(this::viewLocked);
    }

    private SessionView viewLocked() {
        List<SessionView.Item> list = new ArrayList<>();

        for (SessionItem item : items) {
            list.add(new SessionView.Item(item.itemId, item.info.recordId(), item.info.name(), item.info.categoryName(),
                    item.info.mode().name(), item.target.host(), item.target.port(), item.sleepAfterMs.get(),
                    item.status.get().name()));
        }
        SessionView.Progress progressView = null;
        ItemProgress ip = progress.get();
        ScriptSource.Prepared preparedNow = prepared.get();
        EItemState stateNow = state.get();

        if (ip != null && preparedNow != null && stateNow != EItemState.SLEEPING) {
            progressView = new SessionView.Progress(preparedNow.rangeStartUs(),
                    TimeUnit.NANOSECONDS.toMicros(ip.durationNanos()), TimeUnit.NANOSECONDS.toMicros(ip.positionNanos()),
                    ip.sentMessages(), ip.missedMessages(), ip.totalMessages(), ip.sentBytes(),
                    TimeUnit.NANOSECONDS.toMicros(preparedNow.histogram().binNanos()), preparedNow.histogram().counts());
        }
        long sleepLeft = stateNow == EItemState.SLEEPING ? Math.max(0, sleepUntilMs.get() - System.currentTimeMillis()) : 0;
        return new SessionView(id, playlist, startedBy, startedAtMs, version, stateNow.name(), current, list, progressView,
                sleepLeft, new ArrayList<>(log), group == null ? null : new SessionView.Group(group.id, group.size,
                        group.tcpClientCount(), group.connectedClients(), group.started()), speed);
    }

    // ------------------------------------------------------------------ the session thread

    @Override
    public void run() {
        try {
            // the first item always goes through playItem, even when stopped before it began, so it is
            // recorded in History as STOPPED and its pre-taken target is released the usual way
            for (int index = 0; index == 0 || !stopRequested(); index++) {
                SessionItem item = makeCurrent(index);
                if (item == null) break;
                playItem(item, index);
                boolean hasNext = itemAfter(index) != null;
                if (hasNext && !stopRequested() && item.sleepAfterMs.get() > 0) sleepBetweenItems(item);
            }
        } finally {
            try {
                // only if playItem never ran (it failed before the first item): the pre-taken target and port
                if (firstLockKey != null) releasePreAcquired();

                if (group != null) { // no-op once the group has started; no outcome = stopped before playing
                    group.memberEnded(this, stoppedBy.get(), firstOutcome == null ? null : firstOutcome.failure());
                }
            } finally {
                engine.finished(this);
            }
        }
    }

    /** Marks the item at {@code index} as the one playing, or returns null when the list has ended. */
    private SessionItem makeCurrent(int index) {
        return locked(() -> {
            if (index >= items.size()) return null;
            current = index;
            SessionItem item = items.get(index);
            item.status.set(EItemStatus.PLAYING);
            version++;
            return item;
        });
    }

    /** A new Control bound to this thread, so Stop reaches whatever runs next. */
    private Control freshControl() {
        Control fresh = new Control();
        fresh.bind(Thread.currentThread());
        control.set(fresh);
        return fresh;
    }

    private void sleepBetweenItems(SessionItem item) {
        Control sleepControl = freshControl();
        if (stopRequested()) return;
        state.set(EItemState.SLEEPING);
        progress.set(null);
        // sleepAfterMs may be edited while sleeping, so re-read it each slice
        long start = System.currentTimeMillis();
        engine.changed();

        try {
            while (true) {
                long until = start + item.sleepAfterMs.get();
                sleepUntilMs.set(until);
                long left = until - System.currentTimeMillis();
                if (left <= 0) break;
                long sliceNanos = TimeUnit.MILLISECONDS.toNanos(Math.min(left, SLEEP_SLICE_MS));
                PreciseClock.sleepUntil(System.nanoTime() + sliceNanos, sleepControl);
            }
        } catch (StoppedException e) {
            // stop ends the session; run() sees stoppedBy
        }
        Thread.interrupted();
    }

    /** How an item ended. {@code failure} is set only for FAILED. */
    private record Outcome(EItemStatus result, ReplayFailure failure) {
        static final Outcome COMPLETED = new Outcome(EItemStatus.COMPLETED, null);
        static final Outcome STOPPED = new Outcome(EItemStatus.STOPPED, null);

        static Outcome failed(ReplayFailure failure) {
            return new Outcome(EItemStatus.FAILED, failure);
        }
    }

    private void playItem(SessionItem item, int index) {
        Control itemControl = freshControl();
        String stopper = stoppedBy.get();
        if (stopper != null) itemControl.stop(stopper);
        ReplayFailure abort = groupAbort.get();
        if (abort != null) itemControl.fail(abort); // the group ended before this thread got here
        long started = System.currentTimeMillis();
        state.set(EItemState.PREPARING);
        progress.set(null);
        prepared.set(null);
        engine.changed();

        Outcome outcome = playScript(item, index, itemControl);
        if (index == 0) firstOutcome = outcome;

        item.status.set(outcome.result());
        ReplayFailure failure = outcome.failure();

        if (failure != null) {
            log("error", failure.code(), failure.params());
            // a group failure is announced once for the whole group, not by every member
            if (!failure.code().startsWith("GROUP_")) {
                engine.listener().notice("error", failure.code(), failure.params(), id, startedBy);
            }
        }

        int total = locked(() -> {
            version++;
            return items.size();
        });
        engine.listener().itemFinished(historyEntry(item, index, total, started, outcome));
    }

    /** Takes the target, prepares the script and plays it; always releases the target and transport. */
    private Outcome playScript(SessionItem item, int index, Control itemControl) {
        Transport transport = null;
        String lockKey = null;

        try {
            if (index == 0 && firstLockKey != null) {
                lockKey = firstLockKey;
                transport = firstTransport != null ? firstTransport : createTransport(item);
                firstLockKey = null;
                firstTransport = null;
            } else {
                lockKey = engine.acquire(item.info.mode(), item.target, this);
                transport = createTransport(item);
            }
            ScriptSource.Prepared loaded = engine.source().prepare(item.info.recordId());
            itemControl.checkAlive();
            prepared.set(loaded);
            prefetchNext(index);
            ItemProgress itemProgress = new ItemProgress(loaded.script().durationNanos(), loaded.script().messageCount(), speed);
            progress.set(itemProgress);
            // ready before a group's start signal: nothing slow may happen between the start and the first send
            TimeFixer timeFixer = timeFixerFor(loaded);
            boolean inGroup = index == 0 && group != null;
            long startAtNanos = inGroup ? waitForGroupStart(transport, itemControl) : 0;

            ItemPlayer.play(loaded.script(), transport, itemControl, itemProgress, newState -> {
                state.set(newState);
                engine.changed();
            }, this::log, timeFixer, inGroup, startAtNanos, speed);

            if (timeFixer != null && timeFixer.stats().clampedValues() > 0) {
                log("warning", "LOG_TIMEFIX_CLAMPED", Map.of("count", timeFixer.stats().clampedValues()));
            }
            return Outcome.COMPLETED;
        } catch (RuntimeException e) {
            return outcomeOf(e, itemControl);
        } finally {
            if (transport != null) transport.close();
            engine.release(lockKey, this);
            Thread.interrupted();
        }
    }

    /**
     * The script is loaded: get ready and wait for the group's start signal. A TCP client first
     * waits for its service to connect (and again if it disconnects before the start); any other
     * member opens its transport (a TCP server's connection is made now, not after the start, so its
     * first message is not late) and is then ready.
     *
     * @return the group's start instant ({@link System#nanoTime()}); the transport is open by then
     */
    private long waitForGroupStart(Transport transport, Control itemControl) {
        TcpListenTransport tcpClient = transport instanceof TcpListenTransport listening ? listening : null;

        if (tcpClient != null) {
            tcpClient.failOnDisconnect(false);
            connectForGroup(tcpClient, itemControl);
        } else {
            setState(EItemState.CONNECTING);
            transport.open(itemControl); // a strict TCP server that cannot connect fails here, so the group never starts
            if (transport.isConnected()) log("info", "LOG_CONNECTED", Map.of());
            group.markReady(this);
        }
        setState(EItemState.WAITING_FOR_GROUP);

        while (!group.waitForStart(GROUP_WAIT_SLICE_MS)) {
            itemControl.checkAlive(); // Stop, or the group failed

            if (tcpClient != null && tcpClient.peerLeft()) {
                group.markNotReady(this);
                log("warning", "LOG_GROUP_CLIENT_LEFT", Map.of());
                tcpClient.closeConnection();
                connectForGroup(tcpClient, itemControl);
                setState(EItemState.WAITING_FOR_GROUP);
            }
        }

        if (tcpClient != null) {
            tcpClient.failOnDisconnect(true); // from now on a disconnect fails the replay, as usual
            if (tcpClient.peerLeft()) {
                throw new ReplayFailure("CLIENT_DISCONNECTED", Map.of("port", firstItem().target.port(), "reason", "closed by peer"),
                        "Client disconnected just as the group started");
            }
        }
        return group.startAtNanos();
    }

    /** Waits until the service connects to our listening port, then counts this member as ready. */
    private void connectForGroup(TcpListenTransport tcpClient, Control itemControl) {
        setState(EItemState.WAITING_FOR_CONNECTION);
        tcpClient.open(itemControl);
        log("info", "LOG_CONNECTED", Map.of());
        group.markReady(this);
    }

    private void setState(EItemState newState) {
        state.set(newState);
        engine.changed();
    }

    /** The group ended before it started (timeout, or another member failed): end this member too. */
    void failFromGroup(ReplayFailure failure) {
        groupAbort.set(failure);
        control.get().fail(failure);
    }

    /** A time fixer if the record has time fields to fix, else null (the bytes are sent as recorded). */
    private TimeFixer timeFixerFor(ScriptSource.Prepared loaded) {
        TimeFix timeFix = loaded.timeFix();
        if (timeFix == null || timeFix.plan().empty()) return null;

        log("info", "LOG_TIMEFIX_ON", Map.of("icd", timeFix.icdId(), "messages", timeFix.plan().messageCount()));
        return new TimeFixer(timeFix.plan(), loaded.script().steps(), engine.settings().clock());
    }

    /** Starts preparing the item after {@code index}, if any, while this one plays. */
    private void prefetchNext(int index) {
        SessionItem next = itemAfter(index);
        if (next != null) engine.prefetch(next.info.recordId());
    }

    private SessionItem itemAfter(int index) {
        return locked(() -> index + 1 < items.size() ? items.get(index + 1) : null);
    }

    /** A stop always reads as STOPPED, even if it surfaced as a socket error. */
    private static Outcome outcomeOf(RuntimeException e, Control itemControl) {
        if (e instanceof StoppedException || itemControl.stopped()) return Outcome.STOPPED;
        ReplayFailure failure = e instanceof ReplayFailure f ? f
                : new ReplayFailure("INTERNAL_ERROR", ReplayFailure.reason(e), e.toString());
        return Outcome.failed(failure);
    }

    private HistoryEntry historyEntry(SessionItem item, int index, int total, long startedAtMs, Outcome outcome) {
        ItemProgress ip = progress.get();
        long sent = ip == null ? 0 : ip.sentMessages();
        long totalMessages = ip == null ? 0 : ip.totalMessages();
        long bytes = ip == null ? 0 : ip.sentBytes();
        long missed = ip == null ? 0 : ip.missedMessages();
        ReplayFailure failure = outcome.failure();
        return new HistoryEntry(UUID.randomUUID().toString(), item.info.recordId(),
                item.info.name(), item.info.categoryName(), item.info.mode().name(),
                item.target.describe(item.info.mode()), startedBy, startedAtMs, System.currentTimeMillis(),
                sent, missed, totalMessages, bytes,
                outcome.result().name(), outcome.result() == EItemStatus.STOPPED ? stoppedBy.get() : null,
                failure == null ? null : failure.code(), failure == null ? null : failure.params(),
                playlist ? new HistoryEntry.PlaylistRef(id, index + 1, total, playlistName) : null, speed, id);
    }

    Transport createTransport(SessionItem item) {
        EConnectionMode mode = item.info.mode();

        return switch (mode) {
            case TCP_SERVER -> engine.settings().tcpKeepTrying()
                    ? new TcpKeepTryingTransport(item.target.host(), item.target.port(), engine.settings().connectTimeoutMs(),
                    engine.settings().tcpRetryIntervalMs(), new ConnectionLog(this::log, item.target.describe(item.info.mode()),
                    Math.max(1, TimeUnit.MILLISECONDS.toSeconds(engine.settings().tcpRetryIntervalMs()))))
                    : new TcpConnectTransport(item.target.host(), item.target.port(), engine.settings().connectTimeoutMs());
            case UDP_SERVER -> new UdpSendTransport(item.target.host(), item.target.port());

            case TCP_CLIENT -> {
                TcpListenTransport listener = new TcpListenTransport(item.target.port());
                listener.bind();
                yield listener;
            }
        };
    }

    void log(String level, String code, Map<String, Object> params) {
        SessionView.LogLine line = new SessionView.LogLine(System.currentTimeMillis(), level, code, params);

        locked(() -> {
            log.addLast(line);
            while (log.size() > MAX_LOG) log.removeFirst();
        });
    }
}
