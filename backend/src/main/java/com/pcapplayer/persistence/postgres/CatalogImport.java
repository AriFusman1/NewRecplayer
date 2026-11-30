package com.pcapplayer.persistence.postgres;

import com.pcapplayer.recordManagement.repository.DocumentStore;

import java.io.IOException;
import java.util.List;
import java.util.logging.Logger;

/**
 * Moving to PostgreSQL: on the first start with an empty database, every catalog document already in the blob store
 * (records, categories, ICDs, ...) is copied in. The blob store's JSON objects are left as they are; the captures stay
 * where they are.
 */
public final class CatalogImport {

    private static final Logger LOG = Logger.getLogger(CatalogImport.class.getName());

    private CatalogImport() {
    }

    /** @return how many documents were copied (0 when the database already had a catalog) */
    public static int importIfEmpty(PostgresDocumentStore target, DocumentStore source) throws IOException {
        if (!target.isEmpty()) return 0;
        List<DocumentStore.Document> documents = source.loadAll();
        for (DocumentStore.Document document : documents) target.put(document.kind(), document.id(), document.json());
        if (!documents.isEmpty()) LOG.info("Copied " + documents.size() + " catalog documents from the blob store into PostgreSQL");
        return documents.size();
    }
}
