package com.pcapplayer.cluster;

import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.pcapProcessing.extract.ExtractionSettings;
import com.pcapplayer.pcapProcessing.summary.CaptureScanner;
import com.pcapplayer.pcapProcessing.summary.CaptureSummary;
import com.pcapplayer.testSupport.PostgresTestDatabase;
import com.pcapplayer.uploadHandling.UploadService;
import com.pcapplayer.web.Http;
import com.pcapplayer.web.routes.ClusterRoutes;
import com.zaxxer.hikari.HikariDataSource;
import io.vertx.core.Vertx;
import io.vertx.ext.web.Router;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** An upload received by one pod, saved through another: the second fetches the file from the first. */
class ClusterUploadsTest {

    @TempDir
    Path dir;

    private HikariDataSource dataSource;
    private Vertx vertx;
    private ClusterNode nodeA;
    private ClusterNode nodeB;
    private UploadService uploadsA;
    private UploadService uploadsB;

    @BeforeEach
    void setUp() throws Exception {
        dataSource = PostgresTestDatabase.fresh();
        vertx = Vertx.vertx();
        nodeA = node("pod-a");
        nodeB = node("pod-b");
        uploadsA = uploads(nodeA, "a");
        uploadsB = uploads(nodeB, "b");
    }

    @AfterEach
    void tearDown() throws Exception {
        if (nodeA != null) nodeA.stop();
        if (nodeB != null) nodeB.stop();
        if (vertx != null) vertx.close().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
        if (dataSource != null) dataSource.close();
    }

    private ClusterNode node(String id) throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        ClusterNode node = new ClusterNode(dataSource, id, "127.0.0.1:" + port);
        node.start();
        return node;
    }

    /** An upload registry for a pod, served by that pod's internal routes. */
    private UploadService uploads(ClusterNode node, String name) throws Exception {
        UploadService uploads = new UploadService(dir.resolve("uploads-" + name), new CaptureScanner(ExtractionSettings.defaults()), 60_000);
        uploads.share(new ClusterUploads(node));
        Router router = Router.router(vertx);
        ClusterRoutes.mount(router, new Http(vertx), null, node, uploads, null, null);
        int port = Integer.parseInt(node.address().substring(node.address().lastIndexOf(':') + 1));
        vertx.createHttpServer().requestHandler(router).listen(port, "127.0.0.1").toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
        return uploads;
    }

    /** A "scanned" capture of 300 KB of random bytes registered on pod a. */
    private UploadService.Upload uploadOnA(byte[] content) throws Exception {
        Path file = Files.write(uploadsA.newTempPath(), content);
        CaptureSummary summary = new CaptureSummary("pcap", 10, 1_000_000, 2_000_000, 0, 10, List.of(), List.of(), 0, new long[0]);
        return uploadsA.registerScanned(file, "capture.pcap", content.length, "sha-of-capture", summary, "dana");
    }

    @Test
    void anotherPodFetchesTheFile() throws Exception {
        byte[] content = new byte[300_000];
        new Random(7).nextBytes(content);
        UploadService.Upload onA = uploadOnA(content);

        UploadService.Upload onB = uploadsB.get(onA.id());

        assertEquals(onA.id(), onB.id());
        assertEquals("capture.pcap", onB.originalName());
        assertEquals("sha-of-capture", onB.sha256());
        assertEquals(onA.summary().startUs(), onB.summary().startUs());
        assertNotEquals(onA.path(), onB.path(), "b has its own copy");
        assertArrayEquals(content, Files.readAllBytes(onB.path()));
        assertEquals(onB, uploadsB.get(onA.id()), "fetched once, then local");
    }

    @Test
    void aSavedUploadIsNoLongerOffered() throws Exception {
        UploadService.Upload onA = uploadOnA(new byte[]{1, 2, 3});
        uploadsB.get(onA.id());

        uploadsB.consume(onA.id()); // b saved it as a record

        assertEquals(0, rows("uploads"));
    }

    @Test
    void anUploadOfADeadPodIsGone() throws Exception {
        UploadService.Upload onA = uploadOnA(new byte[]{1, 2, 3});
        execute("update pods set heartbeat = now() - interval '5 minutes' where id = 'pod-a'");

        assertEquals("UPLOAD_EXPIRED", assertThrows(ApiException.class, () -> uploadsB.get(onA.id())).code());
        nodeB.cleanUp();
        assertEquals(0, rows("uploads"));
    }

    @Test
    void unknownUploadsAreExpired() {
        assertEquals("UPLOAD_EXPIRED", assertThrows(ApiException.class, () -> uploadsB.get("no-such-upload")).code());
    }

    private int rows(String table) throws Exception {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement();
             var result = statement.executeQuery("select count(*) from " + table)) {
            result.next();
            return result.getInt(1);
        }
    }

    private void execute(String sql) throws Exception {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
