package com.pcapplayer.persistence.postgres;

import com.pcapplayer.icd.model.IcdSettings;
import com.pcapplayer.pcapProcessing.script.EConnectionMode;
import com.pcapplayer.persistence.filesystem.FileSystemBlobStore;
import com.pcapplayer.playback.model.HistoryEntry;
import com.pcapplayer.recordManagement.model.Category;
import com.pcapplayer.recordManagement.model.Event;
import com.pcapplayer.recordManagement.model.EventTarget;
import com.pcapplayer.recordManagement.model.SavedPlaylist;
import com.pcapplayer.recordManagement.model.Tag;
import com.pcapplayer.recordManagement.repository.BlobDocumentStore;
import com.pcapplayer.recordManagement.repository.CatalogRepository;
import com.pcapplayer.testSupport.PostgresTestDatabase;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The catalog in a real PostgreSQL: every kind round-trips, the blob store's catalog is imported once, two
 * repositories (two pods) see each other's writes, and the advisory lock makes check-then-write atomic across them.
 */
class PostgresCatalogTest {

    @TempDir
    Path dir;

    private HikariDataSource dataSource;
    private FileSystemBlobStore blobs;

    @BeforeEach
    void setUp() throws IOException {
        dataSource = PostgresTestDatabase.fresh();
        blobs = new FileSystemBlobStore(dir.resolve("store"));
    }

    @AfterEach
    void tearDown() {
        if (dataSource != null) dataSource.close();
    }

    private CatalogRepository pod() throws IOException {
        CatalogRepository repo = new CatalogRepository(new PostgresDocumentStore(dataSource), blobs, 50);
        repo.load();
        return repo;
    }

    @Test
    void everyKindRoundTrips() throws IOException {
        CatalogRepository first = pod();
        assertTrue(first.shared());
        Category category = new Category("c1", "Radar", EConnectionMode.UDP_SERVER, 1, "icd-1");
        first.putCategory(category);
        first.saveTags(List.of(new Tag("t1", "Alarm"), new Tag("t2", "Busy")));
        first.putPlaylist(new SavedPlaylist("p1", "Night", List.of(), "tester", 1, "tester", 2));
        byte[] icd = "{ \"id\": \"icd-1\",   \"name\": \"spaced as uploaded\" }".getBytes(StandardCharsets.UTF_8);
        first.putIcdJson("icd-1", icd);
        first.putIcdSettings(new IcdSettings("icd-1", "10.0.0.5", 5100, List.of(1L), 16L, "targets[*].id"));
        first.putEvent(new Event("e1", "Rocket", "", 1, 2, List.of("r1"), "tester", 1, 1, Map.of("r1", new EventTarget("10.0.0.5", 5100))));
        first.addHistory(history("h1"));

        CatalogRepository again = pod();

        assertEquals(List.of(category), again.categories());
        assertEquals(List.of("Alarm", "Busy"), again.tags().stream().map(Tag::name).toList());
        assertEquals("Night", again.playlist("p1").name());
        assertArrayEquals(icd, again.icdJson("icd-1"), "an ICD is kept exactly as uploaded");
        assertEquals(5100, again.icdSettings("icd-1").defaultPort());
        assertEquals("Rocket", again.event("e1").name());
        assertEquals(5100, again.event("e1").targets().get("r1").port());
        assertEquals(List.of("h1"), again.history().stream().map(HistoryEntry::id).toList());

        first.deleteEvent("e1");
        assertNull(pod().event("e1"), "deleted");
    }

    @Test
    void theBlobStoresCatalogIsImportedOnce() throws IOException {
        CatalogRepository old = new CatalogRepository(blobs, 50);
        old.load();
        old.putCategory(new Category("c1", "Radar", EConnectionMode.UDP_SERVER, 1, null));
        old.saveTags(List.of(new Tag("t1", "Alarm")));
        PostgresDocumentStore store = new PostgresDocumentStore(dataSource);

        assertEquals(2, CatalogImport.importIfEmpty(store, new BlobDocumentStore(blobs)));
        assertEquals(0, CatalogImport.importIfEmpty(store, new BlobDocumentStore(blobs)), "only into an empty database");

        CatalogRepository moved = pod();
        assertEquals("Radar", moved.category("c1").name());
        assertEquals("Alarm", moved.tags().get(0).name());
    }

    @Test
    void anotherPodSeesWritesAndDeletes() throws IOException {
        CatalogRepository a = pod();
        CatalogRepository b = pod();

        a.putCategory(new Category("c1", "Radar", EConnectionMode.UDP_SERVER, 1, null));
        assertTrue(b.categories().isEmpty(), "a list shows what this pod has applied so far");
        assertEquals(1, b.refresh());
        assertEquals("Radar", b.category("c1").name());
        assertEquals(0, b.refresh(), "nothing new");

        a.deleteCategory("c1");
        b.refresh();
        assertNull(b.category("c1"));
        assertEquals(0, a.refresh(), "a pod's own writes are not applied twice");
    }

    @Test
    void somethingJustCreatedOnAnotherPodIsFoundById() throws IOException {
        CatalogRepository a = pod();
        CatalogRepository b = pod();

        a.putCategory(new Category("c1", "Radar", EConnectionMode.UDP_SERVER, 1, null));

        assertEquals("Radar", b.category("c1").name(), "a miss looks in the database before saying it does not exist");
        assertNull(b.category("nope"));
    }

    @Test
    void writesThatCommitOutOfOrderAreNotMissed() throws Exception {
        CatalogRepository a = pod();
        CatalogRepository b = pod();
        a.putCategory(new Category("c1", "Radar", EConnectionMode.UDP_SERVER, 1, null));
        long reserved = nextSeq(); // another pod's write took this seq, then was slow to commit
        a.putCategory(new Category("c2", "Sonar", EConnectionMode.UDP_SERVER, 1, null));
        b.refresh(); // b has now seen a seq above the reserved one

        setSeq("CATEGORY", "c1", "{\"id\":\"c1\",\"name\":\"Late\",\"mode\":\"UDP_SERVER\",\"createdAtMs\":1,\"icdId\":null}", reserved);
        b.refresh();
        assertEquals("Late", b.category("c1").name(), "found by looking back");
    }

    @Test
    void aFullCheckFindsAnyRowThatChanged() throws Exception {
        CatalogRepository a = pod();
        PostgresDocumentStore store = new PostgresDocumentStore(dataSource);
        CatalogRepository b = new CatalogRepository(store, blobs, 50);
        b.load();
        for (int i = 0; i < 600; i++) a.putCategory(new Category("c" + i, "Cat " + i, EConnectionMode.UDP_SERVER, 1, null));
        b.refresh();
        setSeq("CATEGORY", "c5", "{\"id\":\"c5\",\"name\":\"Old row\",\"mode\":\"UDP_SERVER\",\"createdAtMs\":1,\"icdId\":null}", 3);

        b.refresh();
        assertEquals("Cat 5", b.category("c5").name(), "beyond the look-back window");
        store.requestFullCheck();
        b.refresh();
        assertEquals("Old row", b.category("c5").name());
    }

    @Test
    void checkThenWriteIsAtomicAcrossPods() throws Exception {
        List<CatalogRepository> pods = List.of(pod(), pod(), pod());
        AtomicInteger created = new AtomicInteger();
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(pods.size() * 2);
        List<Future<?>> done = new ArrayList<>();

        for (int i = 0; i < pods.size() * 2; i++) {
            CatalogRepository repo = pods.get(i % pods.size());
            done.add(threads.submit(() -> {
                go.await();
                return repo.exclusive(() -> {
                    if (repo.categories().stream().anyMatch(category -> category.name().equals("Radar"))) return null;
                    sleep(30); // widen the race
                    try {
                        repo.putCategory(new Category("c" + System.nanoTime(), "Radar", EConnectionMode.UDP_SERVER, 1, null));
                    } catch (IOException e) {
                        throw new IllegalStateException(e);
                    }
                    created.incrementAndGet();
                    return null;
                });
            }));
        }
        go.countDown();
        for (Future<?> future : done) future.get(30, TimeUnit.SECONDS);
        threads.shutdown();

        assertEquals(1, created.get(), "only one pod created it");
        assertEquals(1, pod().categories().size());
    }

    @Test
    void historyFromSeveralPodsIsKept() throws Exception {
        CatalogRepository a = pod();
        CatalogRepository b = pod();
        ExecutorService threads = Executors.newFixedThreadPool(2);
        Future<?> fromA = threads.submit(() -> addAll(a, "a"));
        Future<?> fromB = threads.submit(() -> addAll(b, "b"));
        fromA.get(30, TimeUnit.SECONDS);
        fromB.get(30, TimeUnit.SECONDS);
        threads.shutdown();

        assertEquals(20, pod().history().size(), "no entry lost to a concurrent write");
    }

    @Test
    void theListenerBringsChangesIn() throws Exception {
        CatalogRepository a = pod();
        PostgresDocumentStore store = new PostgresDocumentStore(dataSource);
        CatalogRepository b = new CatalogRepository(store, blobs, 50);
        b.load();
        CountDownLatch seen = new CountDownLatch(1);
        PostgresChangeListener listener = new PostgresChangeListener(dataSource, store, () -> {
            try {
                if (b.refresh() > 0) seen.countDown();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        });
        listener.start();

        try {
            sleep(300); // LISTEN registered
            long started = System.nanoTime();
            a.putCategory(new Category("c1", "Radar", EConnectionMode.UDP_SERVER, 1, null));
            assertTrue(seen.await(5, TimeUnit.SECONDS));
            assertNotNull(b.category("c1"));
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < PostgresChangeListener.POLL_MS,
                    "woken by the notification, not by the poll");
        } finally {
            listener.stop();
        }
    }

    private Void addAll(CatalogRepository repo, String prefix) throws IOException {
        for (int i = 0; i < 10; i++) repo.addHistory(history(prefix + i));
        return null;
    }

    private static HistoryEntry history(String id) {
        return new HistoryEntry(id, "r1", "rec", "cat", "UDP_SERVER", "10.0.0.1:1", "tester", 1, 2, 1, 0, 1, 1, "COMPLETED",
                null, null, Map.of(), null, 1.0, null);
    }

    private long nextSeq() throws Exception {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("select nextval('catalog_seq')")) {
            rows.next();
            return rows.getLong(1);
        }
    }

    private void setSeq(String kind, String id, String doc, long seq) throws Exception {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("update catalog_documents set doc = ?, seq = ? where kind = ? and id = ?")) {
            statement.setString(1, doc);
            statement.setLong(2, seq);
            statement.setString(3, kind);
            statement.setString(4, id);
            assertEquals(1, statement.executeUpdate());
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
