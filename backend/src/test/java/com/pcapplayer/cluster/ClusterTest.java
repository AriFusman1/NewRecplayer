package com.pcapplayer.cluster;

import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.playback.ReplayEngine;
import com.pcapplayer.playback.ReplayFailure;
import com.pcapplayer.playback.model.ItemRequest;
import com.pcapplayer.playback.model.SessionView;
import com.pcapplayer.playback.model.Target;
import com.pcapplayer.testSupport.PostgresTestDatabase;
import com.pcapplayer.web.Http;
import com.pcapplayer.web.routes.ClusterRoutes;
import com.zaxxer.hikari.HikariDataSource;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServer;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.handler.BodyHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Two pods in one JVM sharing one real PostgreSQL, each with its own engine and its own HTTP server for the calls
 * between pods: the replay limit, targets, Now Playing and actions on another pod's replays.
 */
class ClusterTest {

    private static final int MAX = 10;

    /** One pod: its node, engine, steering, and internal HTTP server. */
    private record Pod(ClusterNode node, ReplayEngine engine, ClusterSessions sessions, HttpServer server) {
    }

    private HikariDataSource dataSource;
    private Vertx vertx;
    private Pod a;
    private Pod b;
    private final List<AutoCloseable> cleanup = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        dataSource = PostgresTestDatabase.fresh();
        vertx = Vertx.vertx();
        a = pod("pod-a");
        b = pod("pod-b");
    }

    @AfterEach
    void tearDown() throws Exception {
        for (Pod pod : new Pod[]{a, b}) {
            if (pod == null) continue;
            pod.engine().stopAll("test");
            waitUntil("pod stopped", () -> !pod.engine().anyRunning());
            pod.sessions().stop();
            pod.node().stop();
        }
        for (AutoCloseable closeable : cleanup) closeable.close();
        if (vertx != null) vertx.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
        if (dataSource != null) dataSource.close();
    }

    private Pod pod(String id) throws Exception {
        int port = freePort();
        ClusterNode node = new ClusterNode(dataSource, id, "127.0.0.1:" + port);
        node.start();
        ReplayEngine engine = new ReplayEngine(new ClusterTestSource(), new QuietListener(),
                new ReplayEngine.Settings(1000, MAX, 60_000, false, 1000), new ClusterReplayCoordination(node));
        ClusterSessions sessions = new ClusterSessions(node, engine, new QuietListener(), new ClusterForwarder(node));
        Router router = Router.router(vertx);
        router.route("/internal/*").handler(BodyHandler.create(false));
        ClusterRoutes.mount(router, new Http(vertx), engine, node, null, null); // uploads and jobs: ClusterUploadsTest, TagJobClusterTest
        HttpServer server = vertx.createHttpServer().requestHandler(router).listen(port, "127.0.0.1")
                .toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
        return new Pod(node, engine, sessions, server);
    }

    @Test
    void theLimitHoldsForAllPodsTogether() throws Exception {
        a.engine().startGroup(waiting("a", 5), "dana");

        ReplayFailure refused = assertThrows(ReplayFailure.class, () -> b.engine().startGroup(waiting("b", 6), "omer"));
        assertEquals("ACTIVE_LIMIT", refused.code());
        assertEquals(5, refused.params().get("free"));
        assertEquals(5, b.engine().activeReplays(), "b counts a's replays too");

        b.engine().startGroup(waiting("b", 5), "omer");
        waitUntil("ten in the cluster", () -> a.engine().activeReplays() == MAX && b.engine().activeReplays() == MAX);
        assertEquals("ACTIVE_LIMIT", assertThrows(ReplayFailure.class, () -> a.engine().start(waiting("c", 1), false, "dana")).code());
    }

    @Test
    void slotsComeBackWhenReplaysEnd() throws Exception {
        List<SessionView> started = a.engine().startGroup(waiting("a", 4), "dana");
        a.engine().stopAll("test");
        waitUntil("ended", () -> !a.engine().anyRunning());

        // given back right after the replays leave the engine's list
        waitUntil("slots and targets given back", () -> countQuietly("replay_slots") == 0 && countQuietly("replay_targets") == 0);
        assertEquals(4, started.size());
        b.engine().startGroup(waiting("b", MAX), "omer");
    }

    @Test
    void aTargetInUseOnOnePodIsBusyOnTheOther() throws Exception {
        DatagramSocket service = udpService();
        a.engine().start(List.of(udp("long-a", service)), false, "dana");

        ReplayFailure busy = assertThrows(ReplayFailure.class, () -> b.engine().start(List.of(udp("long-b", service)), false, "omer"));

        assertEquals("TARGET_BUSY", busy.code());
        assertEquals("dana", busy.params().get("by"));
        assertEquals(0, b.engine().views().size(), "nothing started on b");
    }

    @Test
    void nowPlayingShowsEveryPodsReplays() throws Exception {
        SessionView onA = a.engine().start(List.of(udp("long-a", udpService())), false, "dana");
        SessionView onB = b.engine().start(List.of(udp("long-b", udpService())), false, "omer");

        a.sessions().sync();
        b.sessions().sync();
        a.sessions().sync();

        // started in the same millisecond, their order may tie: compare as sets
        assertEquals(Set.of(onA.id(), onB.id()), Set.copyOf(ids(a.sessions().views())));
        assertEquals(Set.of(onA.id(), onB.id()), Set.copyOf(ids(b.sessions().views())));
        assertTrue(b.sessions().anyRunningHere(), "b keeps refreshing the live view for a's replay");
    }

    @Test
    void stopOnAnotherPodReachesTheReplay() throws Exception {
        SessionView onA = a.engine().start(List.of(udp("long-a", udpService())), false, "dana");
        a.sessions().sync();
        b.sessions().sync();

        b.sessions().stop(onA.id(), "omer");

        waitUntil("a's replay stopped", () -> !a.engine().runsHere(onA.id()));
        a.sessions().sync();
        b.sessions().sync();
        assertEquals(List.of(), b.sessions().views());
    }

    @Test
    void aReplayStartedAMomentAgoOnAnotherPodCanBeStopped() throws Exception {
        SessionView onA = a.engine().start(List.of(udp("long-a", udpService())), false, "dana");

        b.sessions().stop(onA.id(), "omer"); // before any sync: b does not know where it runs yet

        waitUntil("a's replay stopped", () -> !a.engine().runsHere(onA.id()));
    }

    @Test
    void anotherPodsErrorsComeBackUnchanged() throws Exception {
        SessionView waitingOnA = a.engine().startGroup(waiting("a", 2), "dana").get(0);
        a.sessions().sync();
        b.sessions().sync();

        ApiException error = assertThrows(ApiException.class, () -> b.sessions().seek(waitingOnA.id(), 1000, "omer"));

        assertEquals("SEEK_NOT_PLAYING", error.code(), "a TCP client still waiting for its connection cannot jump");
        assertEquals("SESSION_NOT_FOUND", assertThrows(ApiException.class, () -> b.sessions().stop("no-such-replay", "omer")).code());
    }

    @Test
    void aDeadPodsReplaysNoLongerCount() throws Exception {
        a.engine().startGroup(waiting("a", 6), "dana");
        a.sessions().sync();
        assertEquals("ACTIVE_LIMIT", assertThrows(ReplayFailure.class, () -> b.engine().startGroup(waiting("b", 6), "omer")).code());

        // pod a stops beating (crash): after the dead timeout its rows no longer count, and b cleans them up
        execute("update pods set heartbeat = now() - interval '5 minutes' where id = 'pod-a'");
        b.node().cleanUp();

        assertEquals(0, count("replay_slots where pod = 'pod-a'"));
        assertEquals(0, count("live_sessions where pod = 'pod-a'"));
        b.engine().startGroup(waiting("b", 6), "omer");
    }

    @Test
    void internalCallsNeedTheSecret() throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        HttpRequest without = HttpRequest.newBuilder(URI.create("http://" + a.node().address() + "/internal/sessions/x/stop"))
                .POST(HttpRequest.BodyPublishers.ofString("{\"by\":\"mallory\"}")).header("content-type", "application/json").build();
        HttpRequest wrong = HttpRequest.newBuilder(URI.create("http://" + a.node().address() + "/internal/sessions/x/stop"))
                .POST(HttpRequest.BodyPublishers.ofString("{\"by\":\"mallory\"}")).header("content-type", "application/json")
                .header(ClusterForwarder.SECRET_HEADER, "guess").build();

        assertEquals(403, client.send(without, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(403, client.send(wrong, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(a.node().secret(), b.node().secret(), "the pods share one secret");
    }

    // ------------------------------------------------------------------ helpers

    private List<ItemRequest> waiting(String prefix, int count) throws Exception {
        List<ItemRequest> items = new ArrayList<>();
        for (int i = 0; i < count; i++) items.add(new ItemRequest("listen-" + prefix + i, new Target(null, freePort()), 0));
        return items;
    }

    private DatagramSocket udpService() throws Exception {
        DatagramSocket socket = new DatagramSocket(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        cleanup.add(socket);
        return socket;
    }

    private static ItemRequest udp(String recordId, DatagramSocket to) {
        return new ItemRequest(recordId, new Target("127.0.0.1", to.getLocalPort()), 0);
    }

    private static List<String> ids(List<SessionView> views) {
        return views.stream().map(SessionView::id).toList();
    }

    private int count(String fromWhere) throws Exception {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("select count(*) from " + fromWhere)) {
            rows.next();
            return rows.getInt(1);
        }
    }

    private int countQuietly(String fromWhere) {
        try {
            return count(fromWhere);
        } catch (Exception e) {
            return -1;
        }
    }

    private void execute(String sql) throws Exception {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static int freePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static void waitUntil(String what, BooleanSupplier condition) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);

        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > end) throw new AssertionError("timed out waiting: " + what);
            Thread.sleep(20);
        }
    }
}
