package com.pcapplayer.recordManagement.repository;

import com.pcapplayer.persistence.BlobStore;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Catalog documents as JSON objects in the blob store (S3 or a folder): one process only. */
public class BlobDocumentStore implements DocumentStore {

    private static final String JSON = "application/json";
    private static final int LOAD_THREADS = 16;

    private final BlobStore store;

    public BlobDocumentStore(BlobStore store) {
        this.store = store;
    }

    /** Every document, fetched in parallel (one request each, which adds up on S3) but returned in listing order. */
    @Override
    public List<Document> loadAll() throws IOException {
        List<Document> documents = new ArrayList<>();

        for (EDocumentKind kind : EDocumentKind.values()) {
            if (kind.single()) {
                byte[] json = store.get(kind.key(EDocumentKind.SINGLE_ID));
                if (json != null) documents.add(new Document(kind, EDocumentKind.SINGLE_ID, json));
                continue;
            }
            List<String> keys = store.list(kind.prefix()).stream().filter(key -> key.endsWith(".json")).toList();
            documents.addAll(fetch(kind, keys));
        }
        return documents;
    }

    private List<Document> fetch(EDocumentKind kind, List<String> keys) throws IOException {
        if (keys.isEmpty()) return List.of();
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(LOAD_THREADS, keys.size()));

        try {
            List<Future<byte[]>> pending = new ArrayList<>();
            for (String key : keys) pending.add(pool.submit(() -> store.get(key)));
            List<Document> documents = new ArrayList<>();

            for (int i = 0; i < keys.size(); i++) {
                byte[] json = await(pending.get(i));
                if (json != null) documents.add(new Document(kind, idOf(kind, keys.get(i)), json));
            }
            return documents;
        } finally {
            pool.shutdownNow();
        }
    }

    private static String idOf(EDocumentKind kind, String key) {
        return key.substring(kind.prefix().length(), key.length() - ".json".length());
    }

    private static byte[] await(Future<byte[]> future) throws IOException {
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while loading metadata", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException ioError) throw ioError;
            throw new IOException(e.getCause());
        }
    }

    @Override
    public void put(EDocumentKind kind, String id, byte[] json) throws IOException {
        store.put(kind.key(id), json, JSON);
    }

    @Override
    public void delete(EDocumentKind kind, String id) throws IOException {
        store.delete(kind.key(id));
    }
}
