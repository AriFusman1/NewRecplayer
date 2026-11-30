package com.pcapplayer.persistence.postgres;

import com.pcapplayer.recordManagement.repository.DocumentStore;
import com.pcapplayer.recordManagement.repository.EDocumentKind;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Catalog documents in PostgreSQL ({@code catalog_documents}), shared by every pod.
 * <ul>
 *   <li>Every write and delete takes the next {@code catalog_seq} value and sends {@code NOTIFY pcap_catalog}.</li>
 *   <li>{@link #changes} returns what changed since the last call. Writes of different pods may commit out of seq
 *       order, so it looks back {@link #LOOKBACK} seq numbers and compares each row's seq with the one already
 *       applied; {@link #requestFullCheck} makes the next call compare every row (the change listener asks for it
 *       every minute). Only the rows that changed are fetched with their JSON.</li>
 *   <li>{@link #locked} holds a transaction-scoped advisory lock: catalog rules (unique names, ...) hold across
 *       pods. The writes themselves use other connections and commit at once.</li>
 * </ul>
 * Thread safety: {@link #changes} and the seen-seq bookkeeping are called under the repository's write lock.
 */
public class PostgresDocumentStore implements DocumentStore {

    /** The advisory lock id of the catalog ("PCAPCAT"). */
    static final long CATALOG_LOCK = 0x50_43_41_50_43_41_54L;
    /** The NOTIFY channel. */
    public static final String CHANNEL = "pcap_catalog";
    private static final int LOOKBACK = 500;

    private final DataSource dataSource;
    private final Map<String, Long> appliedSeq = new HashMap<>();
    private final ThreadLocal<Connection> lockConnection = new ThreadLocal<>();
    private long lastSeq;
    private volatile boolean fullCheck;

    public PostgresDocumentStore(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public boolean shared() {
        return true;
    }

    /** True when the table has no rows at all (a new database). */
    public boolean isEmpty() throws IOException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("select 1 from catalog_documents limit 1");
             ResultSet rows = statement.executeQuery()) {
            return !rows.next();
        } catch (SQLException e) {
            throw failure("check the catalog", e);
        }
    }

    @Override
    public List<Document> loadAll() throws IOException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("select kind, id, doc, seq from catalog_documents order by seq");
             ResultSet rows = statement.executeQuery()) {
            List<Document> documents = new ArrayList<>();
            appliedSeq.clear();
            lastSeq = 0;

            while (rows.next()) {
                EDocumentKind kind = EDocumentKind.valueOf(rows.getString(1));
                String doc = rows.getString(3);
                long seq = rows.getLong(4);
                appliedSeq.put(key(kind, rows.getString(2)), seq);
                lastSeq = Math.max(lastSeq, seq);
                if (doc != null) documents.add(new Document(kind, rows.getString(2), doc.getBytes(StandardCharsets.UTF_8)));
            }
            return documents;
        } catch (SQLException e) {
            throw failure("load the catalog", e);
        }
    }

    @Override
    public void put(EDocumentKind kind, String id, byte[] json) throws IOException {
        write("insert into catalog_documents (kind, id, doc, seq) values (?, ?, ?, nextval('catalog_seq')) "
                + "on conflict (kind, id) do update set doc = excluded.doc, seq = excluded.seq returning seq", kind, id,
                new String(json, StandardCharsets.UTF_8));
    }

    @Override
    public void delete(EDocumentKind kind, String id) throws IOException {
        write("update catalog_documents set doc = null, seq = nextval('catalog_seq') where kind = ? and id = ? returning seq",
                kind, id, null);
    }

    private void write(String sql, EDocumentKind kind, String id, String doc) throws IOException {
        try (Connection connection = dataSource.getConnection()) {
            Long seq = null;

            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, kind.name());
                statement.setString(2, id);
                if (doc != null) statement.setString(3, doc);

                try (ResultSet rows = statement.executeQuery()) {
                    if (rows.next()) seq = rows.getLong(1);
                }
            }
            if (seq == null) return; // deleting what was never stored

            synchronized (appliedSeq) {
                appliedSeq.put(key(kind, id), seq);
            }
            notifyChange(connection, seq);
        } catch (SQLException e) {
            throw failure("store " + kind + " " + id, e);
        }
    }

    private static void notifyChange(Connection connection, long seq) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("select pg_notify(?, ?)")) {
            statement.setString(1, CHANNEL);
            statement.setString(2, Long.toString(seq));
            statement.execute();
        }
    }

    /** Makes the next {@link #changes} call compare every row, not only the recent ones. */
    public void requestFullCheck() {
        fullCheck = true;
    }

    @Override
    public List<Document> changes() throws IOException {
        boolean all = fullCheck;
        fullCheck = false;
        long from = all ? 0 : Math.max(0, lastSeq - LOOKBACK);

        try (Connection connection = dataSource.getConnection()) {
            List<String[]> changed = new ArrayList<>();
            long maxSeq = lastSeq;

            try (PreparedStatement statement = connection.prepareStatement("select kind, id, seq from catalog_documents where seq > ?")) {
                statement.setLong(1, from);

                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        String key = rows.getString(1) + ":" + rows.getString(2);
                        long seq = rows.getLong(3);
                        maxSeq = Math.max(maxSeq, seq);
                        Long applied;
                        synchronized (appliedSeq) {
                            applied = appliedSeq.get(key);
                        }
                        if (applied == null || applied != seq) changed.add(new String[]{rows.getString(1), rows.getString(2)});
                    }
                }
            }
            lastSeq = maxSeq;
            return fetch(connection, changed);
        } catch (SQLException e) {
            throw failure("read catalog changes", e);
        }
    }

    private List<Document> fetch(Connection connection, List<String[]> keys) throws SQLException {
        List<Document> documents = new ArrayList<>();
        if (keys.isEmpty()) return documents;

        try (PreparedStatement statement = connection.prepareStatement("select doc, seq from catalog_documents where kind = ? and id = ?")) {
            for (String[] key : keys) {
                statement.setString(1, key[0]);
                statement.setString(2, key[1]);

                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next()) continue;
                    String doc = rows.getString(1);
                    synchronized (appliedSeq) {
                        appliedSeq.put(key[0] + ":" + key[1], rows.getLong(2));
                    }
                    documents.add(new Document(EDocumentKind.valueOf(key[0]), key[1], doc == null ? null : doc.getBytes(StandardCharsets.UTF_8)));
                }
            }
        }
        return documents;
    }

    @Override
    public <T> T locked(Supplier<T> work) {
        if (lockConnection.get() != null) return work.get(); // reentrant
        Connection connection;

        try {
            connection = dataSource.getConnection();
            connection.setAutoCommit(false);

            try (PreparedStatement statement = connection.prepareStatement("select pg_advisory_xact_lock(?)")) {
                statement.setLong(1, CATALOG_LOCK);
                statement.execute();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot lock the catalog: " + e.getMessage(), e);
        }
        lockConnection.set(connection);

        try {
            T result = work.get();
            connection.commit();
            return result;
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot unlock the catalog: " + e.getMessage(), e);
        } finally {
            lockConnection.remove();
            closeQuietly(connection);
        }
    }

    private static void closeQuietly(Connection connection) {
        try {
            if (!connection.getAutoCommit()) connection.rollback(); // releases the lock if commit was not reached
            connection.setAutoCommit(true);
            connection.close();
        } catch (SQLException ignored) {
            // the pool replaces a broken connection
        }
    }

    private static String key(EDocumentKind kind, String id) {
        return kind.name() + ":" + id;
    }

    private static IOException failure(String what, SQLException e) {
        return new IOException("Cannot " + what + " in PostgreSQL: " + e.getMessage(), e);
    }
}
