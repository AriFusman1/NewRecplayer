package com.pcapplayer.recordManagement.repository;

import java.io.IOException;
import java.util.List;
import java.util.function.Supplier;

/**
 * Where the catalog's documents are kept: JSON objects in the blob store (one process), or a PostgreSQL table that
 * several processes (pods) share. {@link CatalogRepository} keeps everything in memory and writes through to it.
 */
public interface DocumentStore {

    /**
     * One document.
     *
     * @param json the document's JSON, or null for a deleted one (only in {@link #changes})
     */
    record Document(EDocumentKind kind, String id, byte[] json) {
    }

    /** Every document (start-up). */
    List<Document> loadAll() throws IOException;

    void put(EDocumentKind kind, String id, byte[] json) throws IOException;

    void delete(EDocumentKind kind, String id) throws IOException;

    /**
     * Documents written or deleted since the last {@link #loadAll} or {@link #changes} call, by anyone (this process's
     * own writes may come back too: applying them again changes nothing). A store used by one process has none.
     */
    default List<Document> changes() throws IOException {
        return List.of();
    }

    /**
     * Runs {@code work} holding the store-wide lock, so a check-then-write sequence is atomic across processes.
     * Reentrant. A store used by one process needs no lock of its own.
     */
    default <T> T locked(Supplier<T> work) {
        return work.get();
    }

    /** True when other processes share this store (their writes reach this one through {@link #changes}). */
    default boolean shared() {
        return false;
    }
}
