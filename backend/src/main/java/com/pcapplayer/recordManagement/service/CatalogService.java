package com.pcapplayer.recordManagement.service;

import com.pcapplayer.icd.loading.IcdRegistry;
import com.pcapplayer.pcapProcessing.extract.CachingExtractor;
import com.pcapplayer.persistence.FileCache;
import com.pcapplayer.playback.model.HistoryEntry;
import com.pcapplayer.playback.model.ScriptSource;
import com.pcapplayer.recordManagement.model.Category;
import com.pcapplayer.recordManagement.model.Event;
import com.pcapplayer.recordManagement.model.Record;
import com.pcapplayer.recordManagement.model.SavedPlaylist;
import com.pcapplayer.recordManagement.model.Tag;
import com.pcapplayer.recordManagement.repository.CatalogRepository;
import com.pcapplayer.uploadHandling.UploadService;

import java.io.IOException;
import java.time.Clock;
import java.io.UncheckedIOException;
import java.util.List;

/**
 * Entry point to the catalog: builds the services that own each part of it and serves the
 * read-only views (the whole catalog, history).
 * <ul>
 *   <li>{@link #records()}: preview, create, edit and delete records</li>
 *   <li>{@link #taxonomy()}: categories and tags</li>
 *   <li>{@link #playlists()}: saved playlists</li>
 *   <li>{@link #scriptSource()}: records as replay scripts, for the engine</li>
 *   <li>{@link #icds()}: ICDs and which category uses which</li>
 *   <li>{@link #timeFix()}: time-fix profiles</li>
 *   <li>{@link #decoding()}: records decoded with an ICD (debug)</li>
 *   <li>{@link #tagRules()}: auto-tagging rules per category</li>
 *   <li>{@link #events()}: records of several sources from the same time</li>
 *   <li>{@link #tracks()}: how many distinct tracks each record has</li>
 * </ul>
 */
public class CatalogService {

    /** Records an event search checks when no limit is configured. */
    public static final int DEFAULT_MAX_EVENT_RECORDS = 200;

    public record FileView(String id, String sha256, String originalName, long size, String format,
                           String uploadedBy, long uploadedAtMs, long startUs, long endUs) {
    }

    public record Catalog(List<Category> categories, List<Tag> tags, List<Record> records, List<FileView> files,
                          List<SavedPlaylist> playlists, List<Event> events) {
    }

    private final CatalogRepository repo;
    private final RecordService records;
    private final TaxonomyService taxonomy;
    private final PlaylistService playlists;
    private final ScriptSource scriptSource;
    private final RecordDecodeService decoding;
    private final IcdService icds;
    private final TimeFixService timeFix;
    private final TagRuleService tagRules;
    private final EventService events;
    private final TrackCountService tracks;
    private final RelevantPartsService relevantParts;
    private final EventSuggestionService suggestions;
    private final TrackTimelineService trackTimeline;
    private final SensorTimelineService sensorTimeline;
    private final IcdSourcesService icdSources;

    public CatalogService(CatalogRepository repo, UploadService uploads, FileCache cache, CachingExtractor extractor,
                          IcdRegistry builtInIcds, int maxBins, Clock clock, Runnable onChange) {
        this(repo, uploads, cache, extractor, builtInIcds, maxBins, DEFAULT_MAX_EVENT_RECORDS, clock, onChange);
    }

    /** @param maxEventRecords an event search checks at most this many records */
    public CatalogService(CatalogRepository repo, UploadService uploads, FileCache cache, CachingExtractor extractor,
                          IcdRegistry builtInIcds, int maxBins, int maxEventRecords, Clock clock, Runnable onChange) {
        CatalogSupport support = new CatalogSupport(repo, onChange);
        this.repo = repo;
        this.icds = new IcdService(support, builtInIcds);
        this.records = new RecordService(support, uploads, cache, extractor, icds, maxBins);
        this.taxonomy = new TaxonomyService(support, records);
        this.playlists = new PlaylistService(support);
        this.timeFix = new TimeFixService(support, icds, clock);
        this.tagRules = new TagRuleService(support, icds, clock);
        this.scriptSource = new RecordScriptSource(repo, cache, extractor, maxBins, new TimeFixPlans(icds, timeFix));
        this.decoding = new RecordDecodeService(support, cache, extractor, icds);
        this.events = new EventService(support, decoding, icds, maxEventRecords);
        this.tracks = new TrackCountService(support, decoding, icds);
        this.relevantParts = new RelevantPartsService(support, records, icds);
        this.suggestions = new EventSuggestionService(support, decoding, icds);
        this.trackTimeline = new TrackTimelineService(support, decoding, icds);
        this.icdSources = new IcdSourcesService(icds);
        this.sensorTimeline = new SensorTimelineService(support, records, events, decoding, icds, maxEventRecords);
    }

    public RecordService records() {
        return records;
    }

    public TaxonomyService taxonomy() {
        return taxonomy;
    }

    public PlaylistService playlists() {
        return playlists;
    }

    public ScriptSource scriptSource() {
        return scriptSource;
    }

    public IcdService icds() {
        return icds;
    }

    public TimeFixService timeFix() {
        return timeFix;
    }

    public TagRuleService tagRules() {
        return tagRules;
    }

    public RecordDecodeService decoding() {
        return decoding;
    }

    public EventService events() {
        return events;
    }

    public TrackCountService tracks() {
        return tracks;
    }

    public RelevantPartsService relevantParts() {
        return relevantParts;
    }

    public EventSuggestionService suggestions() {
        return suggestions;
    }

    public TrackTimelineService trackTimeline() {
        return trackTimeline;
    }

    public SensorTimelineService sensorTimeline() {
        return sensorTimeline;
    }

    public IcdSourcesService icdSources() {
        return icdSources;
    }

    public Catalog catalog() {
        List<FileView> files = repo.files().stream().map(file -> new FileView(file.id(), file.sha256(), file.originalName(),
                file.size(), file.format(), file.uploadedBy(), file.uploadedAtMs(), file.summary().startUs(), file.summary().endUs())).toList();
        return new Catalog(repo.categories(), repo.tags(), repo.records(), files, repo.playlists(), repo.events());
    }

    public List<HistoryEntry> history() {
        return repo.history();
    }

    public void addHistory(HistoryEntry e) {
        try {
            repo.addHistory(e);
        } catch (IOException ioError) {
            throw new UncheckedIOException(ioError);
        }
    }
}
