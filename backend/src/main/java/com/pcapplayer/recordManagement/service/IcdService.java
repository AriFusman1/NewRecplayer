package com.pcapplayer.recordManagement.service;

import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.icd.loading.IcdLoadException;
import com.pcapplayer.icd.loading.IcdRegistry;
import com.pcapplayer.icd.loading.JsonIcdLoader;
import com.pcapplayer.common.Strings;
import com.pcapplayer.icd.model.IcdDefinition;
import com.pcapplayer.icd.model.IcdSettings;
import com.pcapplayer.icd.tree.ETreeNodeKind;
import com.pcapplayer.icd.tree.IcdTree;
import com.pcapplayer.icd.tree.IcdTreeBuilder;
import com.pcapplayer.icd.tree.IcdTreeMessage;
import com.pcapplayer.icd.tree.IcdTreeNode;
import com.pcapplayer.recordManagement.model.Category;
import com.pcapplayer.recordManagement.model.Record;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import static com.pcapplayer.recordManagement.service.CatalogSupport.writeToStorage;

/**
 * The ICDs the server knows and which category uses which.
 * <ul>
 *   <li>Java ICDs (listed in {@code BuiltInIcds}) are read-only.</li>
 *   <li>JSON ICDs are uploaded through the API and stored as uploaded; uploading the same id replaces it.</li>
 *   <li>Each category uses at most one ICD; one ICD can serve several categories.</li>
 *   <li>A record may have its own ICD, which overrides its category's.</li>
 *   <li>Each ICD has settings: a default play target and its keep-alive message types.</li>
 * </ul>
 */
public class IcdService {

    private static final Logger LOG = Logger.getLogger(IcdService.class.getName());
    private static final Set<ETreeNodeKind> TRACK_ID_KINDS = Set.of(ETreeNodeKind.PRIMITIVE, ETreeNodeKind.ENUM, ETreeNodeKind.STRING,
            ETreeNodeKind.BIT);

    public enum ESource {
        JAVA,
        JSON
    }

    /**
     * One ICD in the list.
     *
     * @param usedBy      ids of the categories using it
     * @param recordCount records that have it as their own ICD
     */
    public record IcdSummary(String id, String name, ESource source, int messageCount, List<String> usedBy, int recordCount,
                             IcdSettings settings) {
    }

    /**
     * New settings of an ICD; null host/port = no default; null track opcode and path = tracks are not counted.
     *
     * @param trackIdPath a field of the {@code trackOpcode} message, as in the ICD tree ({@code targets[*].targetId})
     */
    public record SettingsRequest(String defaultHost, Integer defaultPort, List<Long> keepAliveOpcodes, Long trackOpcode,
                                  String trackIdPath) {
    }

    /** Several records get the same ICD; a null or blank ICD = back to their category's. */
    public record RecordsIcdRequest(List<String> recordIds, String icdId) {
    }

    /** A parsed JSON ICD and the bytes it was parsed from (to notice a replaced file). */
    private record Parsed(byte[] source, IcdDefinition definition) {
    }

    private final CatalogSupport catalog;
    private final IcdRegistry builtIns;
    private final Map<String, Parsed> parsed = new ConcurrentHashMap<>();

    IcdService(CatalogSupport catalog, IcdRegistry builtIns) {
        this.catalog = catalog;
        this.builtIns = builtIns;
    }

    /** The ICD with this id, or null. */
    public IcdDefinition find(String id) {
        if (id == null) return null;
        IcdDefinition builtIn = builtIns.find(id);
        if (builtIn != null) return builtIn;

        byte[] json = catalog.repo.icdJson(id);
        if (json == null) return null;
        Parsed cached = parsed.get(id);
        if (cached != null && cached.source() == json) return cached.definition();

        try {
            IcdDefinition definition = JsonIcdLoader.load(json);
            parsed.put(id, new Parsed(json, definition));
            return definition;
        } catch (IcdLoadException e) {
            LOG.log(Level.WARNING, "Stored ICD " + id + " is invalid: " + e.getMessage());
            return null;
        }
    }

    IcdDefinition require(String id) {
        IcdDefinition icd = find(id);
        if (icd == null) throw ApiException.notFound("ICD_NOT_FOUND", Map.of("id", String.valueOf(id)), "ICD not found");
        return icd;
    }

    /** Every ICD, sorted by id. */
    public List<IcdSummary> list() {
        List<IcdSummary> all = new ArrayList<>();
        for (IcdDefinition icd : builtIns.all()) all.add(summary(icd, ESource.JAVA));

        for (String id : catalog.repo.icdJson().keySet()) {
            IcdDefinition icd = find(id);
            if (icd != null && builtIns.find(id) == null) all.add(summary(icd, ESource.JSON));
        }
        all.sort(Comparator.comparing(IcdSummary::id));
        return all;
    }

    /** Every ICD definition (built-in and uploaded), sorted by id. */
    public List<IcdDefinition> definitions() {
        return list().stream().map(summary -> find(summary.id())).filter(Objects::nonNull).toList();
    }

    public IcdTree tree(String id) {
        return IcdTreeBuilder.of(require(id));
    }

    /** The raw JSON of an uploaded ICD (to download and edit it). */
    public byte[] json(String id) {
        byte[] json = catalog.repo.icdJson(id);
        if (json == null) throw ApiException.notFound("ICD_NOT_FOUND", Map.of("id", id), "No uploaded ICD with this id");
        return json;
    }

    /**
     * Adds an ICD, or replaces the uploaded one with the same id.
     *
     * @throws ApiException 422 ICD_INVALID with every problem ({@code params.problems}: [{path, message}])
     */
    public IcdSummary upload(byte[] json) {
        IcdDefinition icd;

        try {
            icd = JsonIcdLoader.load(json); // parse before taking the lock
        } catch (IcdLoadException e) {
            throw ApiException.unprocessable("ICD_INVALID", Map.of("problems", e.problems(), "count", e.problems().size()),
                    "Invalid ICD");
        }
        if (builtIns.find(icd.id()) != null) throw readOnly(icd.id());

        catalog.mutate(() -> writeToStorage(() -> catalog.repo.putIcdJson(icd.id(), json)));
        return summary(icd, ESource.JSON);
    }

    public void delete(String id) {
        if (builtIns.find(id) != null) throw readOnly(id);

        catalog.mutate(() -> {
            if (catalog.repo.icdJson(id) == null) throw ApiException.notFound("ICD_NOT_FOUND", Map.of("id", id), "ICD not found");
            List<String> users = categoriesUsing(id).stream().map(Category::name).toList();
            if (!users.isEmpty()) throw ApiException.conflict("ICD_IN_USE", Map.of("id", id, "categories", String.join(", ", users)), "ICD in use");
            long records = recordsUsing(id);
            if (records > 0) throw ApiException.conflict("ICD_IN_USE_BY_RECORDS", Map.of("id", id, "count", records), "ICD in use by records");

            writeToStorage(() -> {
                catalog.repo.deleteIcdJson(id);
                catalog.repo.deleteIcdSettings(id);
                catalog.repo.deleteProfile(id); // its time-fix profile
            });
            parsed.remove(id);
        });
    }

    /** Sets (or with null, clears) the category's ICD. Its time-fix profile is kept. */
    public Category setCategoryIcd(String categoryId, String icdId) {
        String id = icdId == null || icdId.isBlank() ? null : icdId.trim();
        if (id != null) require(id);

        return catalog.mutate(() -> {
            Category old = catalog.requireCategory(categoryId);
            Category category = new Category(old.id(), old.name(), old.mode(), old.createdAtMs(), id, old.sensors());
            writeToStorage(() -> catalog.repo.putCategory(category));
            return category;
        });
    }

    // ------------------------------------------------------------------ settings

    /** The ICD's settings; an ICD without saved settings has none. */
    public IcdSettings settings(String icdId) {
        require(icdId);
        return settingsOrEmpty(icdId);
    }

    /** The saved settings, or empty ones (no check that the ICD exists). */
    public IcdSettings settingsOrEmpty(String icdId) {
        IcdSettings settings = catalog.repo.icdSettings(icdId);
        return settings == null ? IcdSettings.empty(icdId) : settings;
    }

    /**
     * Saves an ICD's default play target and keep-alive message types.
     *
     * @throws ApiException 422 ICD_SETTINGS_INVALID when the port is out of range or a message type is not in the ICD
     */
    public IcdSettings saveSettings(String icdId, SettingsRequest request) {
        IcdDefinition icd = require(icdId);
        Integer port = request.defaultPort();

        if (port != null && (port < 1 || port > 65535)) {
            throw ApiException.unprocessable("ICD_SETTINGS_INVALID", Map.of("field", "defaultPort", "value", port), "Port must be 1-65535");
        }
        List<Long> keepAlive = request.keepAliveOpcodes() == null ? List.of()
                : List.copyOf(new LinkedHashSet<>(request.keepAliveOpcodes().stream().filter(Objects::nonNull).toList()));

        for (long opcode : keepAlive) {
            if (icd.message(opcode) == null) {
                throw ApiException.unprocessable("ICD_SETTINGS_INVALID", Map.of("field", "keepAliveOpcodes", "value", opcode),
                        "Not a message type of this ICD");
            }
        }
        String trackIdPath = Strings.blankToNull(request.trackIdPath());
        Long trackOpcode = trackIdPath == null ? null : request.trackOpcode();
        if (trackIdPath != null) requireTrackField(icd, trackOpcode, trackIdPath);
        IcdSettings settings = new IcdSettings(icd.id(), Strings.blankToNull(request.defaultHost()), port, keepAlive, trackOpcode,
                trackIdPath);
        catalog.mutate(() -> writeToStorage(() -> catalog.repo.putIcdSettings(settings)));
        return settings;
    }

    /** The track ID field must be a single value (number, enum, text or bits) of an existing message. */
    private static void requireTrackField(IcdDefinition icd, Long opcode, String path) {
        IcdTreeMessage message = opcode == null ? null : IcdTreeBuilder.of(icd).message(opcode);
        IcdTreeNode node = message == null ? null : message.byPath().get(path);

        if (node == null || !TRACK_ID_KINDS.contains(node.kind())) {
            throw ApiException.unprocessable("ICD_SETTINGS_INVALID", Map.of("field", "trackIdPath", "value", path),
                    "Not a value field of that message");
        }
    }

    // ------------------------------------------------------------------ records

    /**
     * Gives several records the same ICD, or with a blank ICD sends them back to their category's.
     * Records deleted meanwhile are skipped.
     *
     * @return how many records changed
     */
    public int setRecordsIcd(RecordsIcdRequest request) {
        List<String> recordIds = request.recordIds() == null ? List.of() : request.recordIds();
        if (recordIds.isEmpty()) throw ApiException.unprocessable("RECORDS_REQUIRED", "Choose at least one record");
        String icdId = Strings.blankToNull(request.icdId());
        if (icdId != null) require(icdId);
        Map<String, String> icdByRecord = new LinkedHashMap<>();
        for (String recordId : recordIds) icdByRecord.put(recordId, icdId);
        return catalog.mutate(() -> applyIcds(icdByRecord));
    }

    /**
     * Sets each record's own ICD (a null value clears it). Call under {@link CatalogSupport#mutate}.
     *
     * @return how many records changed
     */
    int applyIcds(Map<String, String> icdByRecord) {
        int changed = 0;

        for (Map.Entry<String, String> entry : icdByRecord.entrySet()) {
            Record record = entry.getKey() == null ? null : catalog.repo.record(entry.getKey());
            if (record == null || Objects.equals(record.icdId(), entry.getValue())) continue;
            Record updated = record.withIcd(entry.getValue());
            writeToStorage(() -> catalog.repo.putRecord(updated));
            changed++;
        }
        return changed;
    }

    private long recordsUsing(String icdId) {
        return catalog.repo.records().stream().filter(record -> icdId.equals(record.icdId())).count();
    }

    private List<Category> categoriesUsing(String icdId) {
        return catalog.repo.categories().stream().filter(category -> icdId.equals(category.icdId())).toList();
    }

    private IcdSummary summary(IcdDefinition icd, ESource source) {
        List<String> usedBy = categoriesUsing(icd.id()).stream().map(Category::id).toList();
        return new IcdSummary(icd.id(), icd.name(), source, icd.messages().size(), usedBy, (int) recordsUsing(icd.id()),
                settingsOrEmpty(icd.id()));
    }

    private static ApiException readOnly(String id) {
        return ApiException.conflict("ICD_READ_ONLY", Map.of("id", id), "This ICD is defined in Java and cannot be changed here");
    }
}
