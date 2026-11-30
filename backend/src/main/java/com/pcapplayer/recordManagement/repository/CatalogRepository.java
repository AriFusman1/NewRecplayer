package com.pcapplayer.recordManagement.repository;

import com.fasterxml.jackson.core.type.TypeReference;
import com.pcapplayer.autotag.job.TagJob;
import com.pcapplayer.autotag.rules.CategoryTagRules;
import com.pcapplayer.common.Json;
import com.pcapplayer.icd.model.IcdSettings;
import com.pcapplayer.icd.profile.TimeFixProfile;
import com.pcapplayer.persistence.BlobStore;
import com.pcapplayer.playback.model.HistoryEntry;
import com.pcapplayer.recordManagement.model.Category;
import com.pcapplayer.recordManagement.model.Event;
import com.pcapplayer.recordManagement.model.PcapFile;
import com.pcapplayer.recordManagement.model.Record;
import com.pcapplayer.recordManagement.model.SavedPlaylist;
import com.pcapplayer.recordManagement.model.Tag;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * All metadata, held in memory and written through to a {@link DocumentStore} on every change: JSON objects in the
 * blob store (one process), or a PostgreSQL table shared by several pods. Captures themselves are always in the blob
 * store ({@code pcaps/{fileId}.pcap|pcapng}).
 * <pre>
 * FILE          {@link PcapFile}             RECORD        {@link Record}
 * CATEGORY      {@link Category}             PLAYLIST      {@link SavedPlaylist}
 * ICD           an uploaded ICD, as uploaded  ICD_SETTINGS  {@link IcdSettings}
 * EVENT         {@link Event}                TIME_FIX      {@link TimeFixProfile} of an ICD
 * TAG_RULES     {@link CategoryTagRules}     TAG_JOB       {@link TagJob}
 * TAGS          [{@link Tag}]                HISTORY       [{@link HistoryEntry}] newest first
 * </pre>
 * Guarded by a read/write lock: reads run concurrently and return copies; writes are exclusive. Multi-step mutations
 * run under {@link #exclusive}, which with a shared store also takes the store-wide lock and first applies what other
 * pods wrote. {@link #refresh} applies those writes at any time (the change listener calls it).
 */
public class CatalogRepository {

    private static final Logger LOG = Logger.getLogger(CatalogRepository.class.getName());

    private final DocumentStore documents;
    private final BlobStore store;
    private final int historySize;
    private final Map<String, Category> categories = new LinkedHashMap<>();
    private final Map<String, Record> records = new LinkedHashMap<>();
    private final Map<String, PcapFile> files = new LinkedHashMap<>();
    private final List<Tag> tags = new ArrayList<>();
    private final Map<String, SavedPlaylist> playlists = new LinkedHashMap<>();
    private final Map<String, byte[]> icdJson = new LinkedHashMap<>();
    private final Map<String, TimeFixProfile> profiles = new LinkedHashMap<>();
    private final Map<String, CategoryTagRules> tagRules = new LinkedHashMap<>();
    private final Map<String, TagJob> tagJobs = new LinkedHashMap<>();
    private final Map<String, IcdSettings> icdSettings = new LinkedHashMap<>();
    private final Map<String, Event> events = new LinkedHashMap<>();
    private final TaggingIndex taggingIndex = new TaggingIndex();
    private final List<HistoryEntry> history = new ArrayList<>();
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();

    /** Metadata as JSON objects in {@code store} (one process). */
    public CatalogRepository(BlobStore store, int historySize) {
        this(new BlobDocumentStore(store), store, historySize);
    }

    /**
     * @param documents where the metadata is kept
     * @param store     where the captures are kept
     */
    public CatalogRepository(DocumentStore documents, BlobStore store, int historySize) {
        this.documents = documents;
        this.store = store;
        this.historySize = historySize;
    }

    /** I/O work done while holding the write lock. */
    @FunctionalInterface
    private interface IoAction {
        void run() throws IOException;
    }

    private <T> T read(Supplier<T> work) {
        lock.readLock().lock();

        try {
            return work.get();
        } finally {
            lock.readLock().unlock();
        }
    }

    private void write(IoAction work) throws IOException {
        lock.writeLock().lock();

        try {
            work.run();
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Runs {@code work} holding the write lock (and, with a shared store, the store-wide lock after applying what other
     * pods wrote), so a check-then-write sequence across several calls is atomic. Reentrant: {@code work} may call any
     * method of this class.
     */
    public <T> T exclusive(Supplier<T> work) {
        lock.writeLock().lock();

        try {
            return documents.locked(() -> {
                applyChanges();
                return work.get();
            });
        } finally {
            lock.writeLock().unlock();
        }
    }

    /** True when other pods share the store. */
    public boolean shared() {
        return documents.shared();
    }

    /** Loads everything from the store (startup). */
    public void load() throws IOException {
        write(() -> {
            clearAll();
            for (DocumentStore.Document document : documents.loadAll()) apply(document);
            LOG.info("Loaded " + categories.size() + " categories, " + records.size() + " records, "
                    + files.size() + " files, " + tags.size() + " tags, " + playlists.size() + " playlists, " + history.size() + " history entries, "
                    + icdJson.size() + " ICDs, " + profiles.size() + " time-fix profiles, " + events.size() + " events");
        });
    }

    /**
     * Applies what other pods wrote since the last call.
     *
     * @return how many documents changed
     */
    public int refresh() throws IOException {
        lock.writeLock().lock();

        try {
            return applyChanges();
        } finally {
            lock.writeLock().unlock();
        }
    }

    private int applyChanges() {
        try {
            List<DocumentStore.Document> changes = documents.changes();
            for (DocumentStore.Document document : changes) apply(document);
            return changes.size();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void clearAll() {
        categories.clear();
        records.clear();
        files.clear();
        tags.clear();
        history.clear();
        playlists.clear();
        icdJson.clear();
        profiles.clear();
        tagRules.clear();
        tagJobs.clear();
        icdSettings.clear();
        events.clear();
        taggingIndex.clear();
    }

    /** Puts one document into memory (a null JSON removes it). Call holding the write lock. */
    private void apply(DocumentStore.Document document) throws IOException {
        String id = document.id();
        byte[] json = document.json();

        switch (document.kind()) {
            case CATEGORY -> putOrRemove(categories, id, json, Category.class);
            case FILE -> putOrRemove(files, id, json, PcapFile.class);
            case RECORD -> {
                taggingIndex.remove(records.get(id));
                putOrRemove(records, id, json, Record.class);
                Record record = records.get(id);
                if (record != null) taggingIndex.add(record);
            }
            case PLAYLIST -> putOrRemove(playlists, id, json, SavedPlaylist.class);
            case ICD -> {
                if (json == null) icdJson.remove(id);
                else icdJson.put(id, json);
            }
            case ICD_SETTINGS -> putOrRemove(icdSettings, id, json, IcdSettings.class);
            case EVENT -> putOrRemove(events, id, json, Event.class);
            case TIME_FIX -> putOrRemove(profiles, id, json, TimeFixProfile.class);
            case TAG_RULES -> putOrRemove(tagRules, id, json, CategoryTagRules.class);
            case TAG_JOB -> putOrRemove(tagJobs, id, json, TagJob.class);
            case TAGS -> {
                tags.clear();
                if (json != null) tags.addAll(Json.MAPPER.readValue(json, new TypeReference<List<Tag>>() {
                }));
            }
            case HISTORY -> {
                history.clear();
                if (json != null) history.addAll(Json.MAPPER.readValue(json, new TypeReference<List<HistoryEntry>>() {
                }));
            }
        }
    }

    private static <T> void putOrRemove(Map<String, T> into, String id, byte[] json, Class<T> type) throws IOException {
        if (json == null) into.remove(id);
        else into.put(id, Json.read(json, type));
    }

    // ---------------------------------------------------------------- reads

    /**
     * A lookup by id; with a shared store, a miss first applies what other pods wrote and looks again. A user may
     * create something through one pod and use it through another a moment later, before the change listener ran.
     */
    private <T> T orRefresh(Supplier<T> lookup) {
        T found = lookup.get();
        if (found != null || !documents.shared()) return found;

        try {
            refresh();
        } catch (IOException | RuntimeException e) {
            LOG.warning("Cannot read catalog changes: " + e.getMessage());
            return null;
        }
        return lookup.get();
    }

    public List<Category> categories() {
        return read(() -> new ArrayList<>(categories.values()));
    }

    public Category category(String id) {
        return orRefresh(() -> read(() -> categories.get(id)));
    }

    public List<Record> records() {
        return read(() -> new ArrayList<>(records.values()));
    }

    public Record record(String id) {
        return orRefresh(() -> read(() -> records.get(id)));
    }

    public List<PcapFile> files() {
        return read(() -> new ArrayList<>(files.values()));
    }

    public PcapFile file(String id) {
        return orRefresh(() -> read(() -> files.get(id)));
    }

    public PcapFile fileBySha(String sha256) {
        return read(() -> files.values().stream().filter(file -> file.sha256().equals(sha256)).findFirst().orElse(null));
    }

    public List<Tag> tags() {
        return read(() -> new ArrayList<>(tags));
    }

    public List<SavedPlaylist> playlists() {
        return read(() -> new ArrayList<>(playlists.values()));
    }

    public SavedPlaylist playlist(String id) {
        return orRefresh(() -> read(() -> playlists.get(id)));
    }

    public List<HistoryEntry> history() {
        return read(() -> new ArrayList<>(history));
    }

    /** The uploaded ICD files by id (the arrays are not copied: treat them as read-only). */
    public Map<String, byte[]> icdJson() {
        return read(() -> new LinkedHashMap<>(icdJson));
    }

    public byte[] icdJson(String id) {
        return orRefresh(() -> read(() -> icdJson.get(id)));
    }

    /** The time-fix profile of an ICD (or, before migration, of a category id). */
    public TimeFixProfile profile(String icdId) {
        return read(() -> profiles.get(icdId));
    }

    /** Every time-fix profile by its key: an ICD id (or a category id, before migration). */
    public Map<String, TimeFixProfile> profiles() {
        return read(() -> new LinkedHashMap<>(profiles));
    }

    /** The category's auto-tagging rules, or null if it has none saved. */
    public CategoryTagRules tagRules(String categoryId) {
        return read(() -> tagRules.get(categoryId));
    }

    /**
     * Records filtered by their auto-tagging statistics, answered from an index. Every filter is
     * optional (null); the ones given must all hold.
     *
     * @param rule     matched this rule (ignoring case)
     * @param opcode   has at least {@code minCount} messages of this type
     */
    public List<Record> taggedRecords(String categoryId, String rule, Long opcode, long minCount) {
        return read(() -> {
            Set<String> ids = null;
            if (rule != null) ids = new HashSet<>(taggingIndex.withRule(rule));

            if (opcode != null) {
                Set<String> withCount = taggingIndex.withCount(opcode, minCount);
                if (ids == null) ids = withCount;
                else ids.retainAll(withCount);
            }
            Set<String> selected = ids;
            return records.values().stream()
                    .filter(record -> selected == null || selected.contains(record.id()))
                    .filter(record -> categoryId == null || record.categoryId().equals(categoryId))
                    .toList();
        });
    }

    /** The ICD's settings, or null if none were saved. */
    public IcdSettings icdSettings(String icdId) {
        return read(() -> icdSettings.get(icdId));
    }

    public List<IcdSettings> allIcdSettings() {
        return read(() -> new ArrayList<>(icdSettings.values()));
    }

    public List<Event> events() {
        return read(() -> new ArrayList<>(events.values()));
    }

    public Event event(String id) {
        return orRefresh(() -> read(() -> events.get(id)));
    }

    public List<TagJob> tagJobs() {
        return read(() -> new ArrayList<>(tagJobs.values()));
    }

    public TagJob tagJob(String id) {
        return orRefresh(() -> read(() -> tagJobs.get(id)));
    }

    // ---------------------------------------------------------------- writes

    /** Writes a document through and puts it in memory. */
    private void save(EDocumentKind kind, String id, Object value) throws IOException {
        byte[] json = value instanceof byte[] raw ? raw : Json.bytes(value);

        write(() -> {
            documents.put(kind, id, json);
            apply(new DocumentStore.Document(kind, id, json));
        });
    }

    /** Deletes a document and removes it from memory. */
    private void remove(EDocumentKind kind, String id) throws IOException {
        write(() -> {
            documents.delete(kind, id);
            apply(new DocumentStore.Document(kind, id, null));
        });
    }

    public void putCategory(Category category) throws IOException {
        save(EDocumentKind.CATEGORY, category.id(), category);
    }

    public void deleteCategory(String id) throws IOException {
        remove(EDocumentKind.CATEGORY, id);
    }

    public void putRecord(Record record) throws IOException {
        save(EDocumentKind.RECORD, record.id(), record);
    }

    public void deleteRecord(String id) throws IOException {
        remove(EDocumentKind.RECORD, id);
    }

    /** Uploads the capture first, then its metadata, so a listed file always has its bytes. */
    public void putFile(PcapFile file, Path localCopy) throws IOException {
        write(() -> {
            store.putFile(file.objectKey(), localCopy, "application/vnd.tcpdump.pcap");
            byte[] json = Json.bytes(file);
            documents.put(EDocumentKind.FILE, file.id(), json);
            apply(new DocumentStore.Document(EDocumentKind.FILE, file.id(), json));
        });
    }

    public void deleteFile(String id) throws IOException {
        write(() -> {
            PcapFile file = files.get(id);
            if (file == null) return;
            documents.delete(EDocumentKind.FILE, id);
            store.delete(file.objectKey());
            files.remove(id);
        });
    }

    public void putPlaylist(SavedPlaylist playlist) throws IOException {
        save(EDocumentKind.PLAYLIST, playlist.id(), playlist);
    }

    public void deletePlaylist(String id) throws IOException {
        remove(EDocumentKind.PLAYLIST, id);
    }

    public void putIcdJson(String id, byte[] json) throws IOException {
        save(EDocumentKind.ICD, id, json);
    }

    public void deleteIcdJson(String id) throws IOException {
        remove(EDocumentKind.ICD, id);
    }

    /** Saves an ICD's time-fix profile (keyed by its ICD). */
    public void putProfile(TimeFixProfile profile) throws IOException {
        save(EDocumentKind.TIME_FIX, profile.icdId(), profile);
    }

    /** Deletes the profile with this key (an ICD id, or a category id from before migration), if there is one. */
    public void deleteProfile(String key) throws IOException {
        if (profile(key) != null) remove(EDocumentKind.TIME_FIX, key);
    }

    public void putTagRules(CategoryTagRules rules) throws IOException {
        save(EDocumentKind.TAG_RULES, rules.categoryId(), rules);
    }

    /** Deletes a category's auto-tagging rules, if it has any. */
    public void deleteTagRules(String categoryId) throws IOException {
        if (tagRules(categoryId) != null) remove(EDocumentKind.TAG_RULES, categoryId);
    }

    public void putTagJob(TagJob job) throws IOException {
        save(EDocumentKind.TAG_JOB, job.id(), job);
    }

    public void putIcdSettings(IcdSettings settings) throws IOException {
        save(EDocumentKind.ICD_SETTINGS, settings.icdId(), settings);
    }

    /** Deletes an ICD's settings, if it has any. */
    public void deleteIcdSettings(String icdId) throws IOException {
        if (icdSettings(icdId) != null) remove(EDocumentKind.ICD_SETTINGS, icdId);
    }

    public void putEvent(Event event) throws IOException {
        save(EDocumentKind.EVENT, event.id(), event);
    }

    public void deleteEvent(String id) throws IOException {
        remove(EDocumentKind.EVENT, id);
    }

    public void saveTags(Collection<Tag> newTags) throws IOException {
        save(EDocumentKind.TAGS, EDocumentKind.SINGLE_ID, new ArrayList<>(newTags));
    }

    /** Adds a run at the top, keeping the newest {@code historySize}. Atomic across pods with a shared store. */
    public void addHistory(HistoryEntry e) throws IOException {
        try {
            exclusive(() -> {
                List<HistoryEntry> copy = new ArrayList<>(history);
                copy.add(0, e);
                while (copy.size() > historySize) copy.remove(copy.size() - 1);

                try {
                    save(EDocumentKind.HISTORY, EDocumentKind.SINGLE_ID, copy);
                } catch (IOException ioError) {
                    throw new UncheckedIOException(ioError);
                }
                return null;
            });
        } catch (UncheckedIOException ioError) {
            throw ioError.getCause();
        }
    }
}
