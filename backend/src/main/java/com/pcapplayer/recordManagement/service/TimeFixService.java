package com.pcapplayer.recordManagement.service;

import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.icd.model.IcdDefinition;
import com.pcapplayer.icd.profile.MessageTimeFix;
import com.pcapplayer.icd.profile.ProfileCheck;
import com.pcapplayer.icd.profile.TimeFieldRef;
import com.pcapplayer.icd.profile.TimeFixProfile;
import com.pcapplayer.icd.profile.TimeFixProfileValidator;
import com.pcapplayer.icd.tree.IcdTree;
import com.pcapplayer.icd.tree.IcdTreeBuilder;
import com.pcapplayer.pcapProcessing.diagnostics.Warning;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import static com.pcapplayer.recordManagement.service.CatalogSupport.writeToStorage;

/**
 * Time-fix profiles: per ICD, which time fields of which messages playback rewrites. Every record whose messages
 * follow that ICD (its own ICD, or its category's) is fixed with it. If the ICD is replaced by an upload, the profile
 * is checked again when shown, and problems (a field that disappeared) are reported.
 * <p>
 * Profiles used to belong to categories; {@link #migrateToIcds} moves those to their ICD once.
 */
public class TimeFixService {

    private static final Logger LOG = Logger.getLogger(TimeFixService.class.getName());

    /** What the time-fix screen needs in one call. */
    public record TimeFixView(String icdId, TimeFixProfile profile, IcdTree tree, List<Warning> warnings) {
    }

    /** The edited profile. */
    public record SaveRequest(List<MessageTimeFix> messages) {
    }

    /** The saved profile and the warnings about it. */
    public record SaveResult(TimeFixProfile profile, List<Warning> warnings) {
    }

    private final CatalogSupport catalog;
    private final IcdService icds;
    private final Clock clock;

    TimeFixService(CatalogSupport catalog, IcdService icds, Clock clock) {
        this.catalog = catalog;
        this.icds = icds;
        this.clock = clock;
    }

    public TimeFixView get(String icdId) {
        IcdDefinition icd = icds.require(icdId);
        TimeFixProfile profile = catalog.repo.profile(icd.id());
        IcdTree tree = IcdTreeBuilder.of(icd);
        List<Warning> warnings = new ArrayList<>();

        if (profile != null) {
            ProfileCheck check = TimeFixProfileValidator.check(profile.messages(), tree, nowNanos());
            warnings.addAll(check.errors()); // e.g. the ICD was replaced and a path disappeared
            warnings.addAll(check.warnings());
        }
        return new TimeFixView(icd.id(), profile, tree, warnings);
    }

    /**
     * Validates and saves the ICD's profile.
     *
     * @throws ApiException 422 with every error ({@code params.errors}); 404 ICD_NOT_FOUND
     */
    public SaveResult save(String icdId, SaveRequest request) {
        IcdDefinition icd = icds.require(icdId);
        List<MessageTimeFix> messages = normalize(request == null ? null : request.messages());
        ProfileCheck check = TimeFixProfileValidator.check(messages, IcdTreeBuilder.of(icd), nowNanos());
        if (!check.errors().isEmpty()) throw CatalogSupport.validationFailed(check.errors());
        TimeFixProfile profile = new TimeFixProfile(null, icd.id(), clock.millis(), messages);
        catalog.mutate(() -> writeToStorage(() -> catalog.repo.putProfile(profile)));
        return new SaveResult(profile, check.warnings());
    }

    /** The profile playback uses for records of this ICD, or null: none saved, or empty. */
    public TimeFixProfile activeProfile(String icdId) {
        if (icdId == null) return null;
        TimeFixProfile profile = catalog.repo.profile(icdId);
        return profile == null || profile.messages().isEmpty() ? null : profile;
    }

    /**
     * Profiles saved per category (before profiles belonged to ICDs) move to their ICD. When several categories had
     * profiles for the same ICD, the most recently saved one moves and the others stay where they are (unused), with a
     * warning in the log. Run at start-up; atomic across pods.
     *
     * @return how many profiles moved
     */
    public int migrateToIcds() {
        return catalog.mutate(() -> {
            int moved = 0;

            List<Map.Entry<String, TimeFixProfile>> newestFirst = new ArrayList<>(catalog.repo.profiles().entrySet());
            newestFirst.sort(Comparator.comparingLong((Map.Entry<String, TimeFixProfile> entry) -> entry.getValue().updatedAtMs()).reversed());

            for (Map.Entry<String, TimeFixProfile> entry : newestFirst) {
                TimeFixProfile profile = entry.getValue();
                String key = entry.getKey();
                if (profile.icdId() == null || key.equals(profile.icdId())) continue;

                if (catalog.repo.profile(profile.icdId()) != null) {
                    LOG.warning("Time-fix profile of category " + key + " not moved: ICD " + profile.icdId() + " already has one");
                    continue;
                }
                writeToStorage(() -> {
                    catalog.repo.putProfile(profile);
                    catalog.repo.deleteProfile(key);
                });
                moved++;
            }
            if (moved > 0) LOG.info("Moved " + moved + " time-fix profiles from their category to their ICD");
            return moved;
        });
    }

    /** Drops entries with neither a base nor fields, and turns a missing field list into an empty one. */
    private static List<MessageTimeFix> normalize(List<MessageTimeFix> messages) {
        List<MessageTimeFix> result = new ArrayList<>();
        if (messages == null) return result;

        for (MessageTimeFix message : messages) {
            List<TimeFieldRef> fields = message.fields() == null ? List.of() : message.fields();
            if (message.base() == null && fields.isEmpty()) continue;
            result.add(new MessageTimeFix(message.opcode(), message.base(), fields));
        }
        return result;
    }

    private long nowNanos() {
        Instant now = clock.instant();
        return now.getEpochSecond() * 1_000_000_000L + now.getNano();
    }
}
