package com.pcapplayer.recordManagement.service;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pcapplayer.common.Json;
import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.icd.loading.IcdProblem;
import com.pcapplayer.icd.model.IcdSettings;
import com.pcapplayer.icd.profile.MessageTimeFix;
import com.pcapplayer.icd.profile.TimeFieldRef;
import com.pcapplayer.icd.profile.TimeFixProfile;
import com.pcapplayer.icd.timefix.ETimeKind;
import com.pcapplayer.pcapProcessing.diagnostics.Warning;
import com.pcapplayer.pcapProcessing.script.EConnectionMode;
import com.pcapplayer.recordManagement.model.Category;
import com.pcapplayer.testSupport.SampleIcdMessages;
import com.pcapplayer.testSupport.TestCatalog;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ICD upload, category mapping and time-fix profiles, stored and reloaded through the real repository. */
class IcdAndTimeFixServiceTest {

    @TempDir
    Path dir;

    private TestCatalog test;
    private IcdService icds;
    private TimeFixService timeFix;

    @BeforeEach
    void setUp() throws IOException {
        test = new TestCatalog(dir, SampleIcdMessages.icd()); // "sample-v1" is a Java ICD here
        icds = test.catalog.icds();
        timeFix = test.catalog.timeFix();
    }

    @Test
    void uploadListReplaceAndDelete() throws IOException {
        IcdService.IcdSummary uploaded = icds.upload(json("uploaded-v1", "Uploaded"));
        assertEquals(new IcdService.IcdSummary("uploaded-v1", "Uploaded", IcdService.ESource.JSON, 2, List.of(), 0,
                IcdSettings.empty("uploaded-v1")), uploaded);
        assertEquals(List.of("sample-v1", "uploaded-v1"), icds.list().stream().map(IcdService.IcdSummary::id).toList());
        assertEquals(IcdService.ESource.JAVA, icds.list().get(0).source());

        icds.upload(json("uploaded-v1", "Renamed"));
        assertEquals("Renamed", icds.find("uploaded-v1").name(), "same id replaces");
        assertEquals("Renamed", new TestCatalog(dir).catalog.icds().find("uploaded-v1").name(), "stored");

        icds.delete("uploaded-v1");
        assertNull(icds.find("uploaded-v1"));
        assertEquals(404, assertThrows(ApiException.class, () -> icds.delete("uploaded-v1")).status());
    }

    @Test
    void anInvalidUploadListsEveryProblem() {
        ApiException error = assertThrows(ApiException.class, () -> icds.upload("{\"id\": \"x\"}".getBytes()));

        assertEquals("ICD_INVALID", error.code());
        @SuppressWarnings("unchecked")
        List<IcdProblem> problems = (List<IcdProblem>) error.params().get("problems");
        assertTrue(problems.stream().anyMatch(problem -> problem.path().equals("$.name")));
        assertTrue(problems.stream().anyMatch(problem -> problem.path().equals("$.messages")));
    }

    @Test
    void javaIcdsAreReadOnly() {
        assertEquals("ICD_READ_ONLY", assertThrows(ApiException.class, () -> icds.upload(json("sample-v1", "Clash"))).code());
        assertEquals("ICD_READ_ONLY", assertThrows(ApiException.class, () -> icds.delete("sample-v1")).code());
    }

    @Test
    void categoriesMapToOneIcdAndAnIcdInUseCannotBeDeleted() throws IOException {
        icds.upload(json("uploaded-v1", "Uploaded"));
        Category radar = category("Radar");
        Category sonar = category("Sonar");

        icds.setCategoryIcd(radar.id(), "uploaded-v1");
        icds.setCategoryIcd(sonar.id(), "uploaded-v1");
        assertEquals(List.of(radar.id(), sonar.id()), icds.list().get(1).usedBy(), "one ICD, several categories");
        assertEquals("ICD_IN_USE", assertThrows(ApiException.class, () -> icds.delete("uploaded-v1")).code());
        assertEquals("ICD_NOT_FOUND", assertThrows(ApiException.class, () -> icds.setCategoryIcd(radar.id(), "nope")).code());

        icds.setCategoryIcd(radar.id(), null);
        icds.setCategoryIcd(sonar.id(), "  ");
        assertNull(test.repo.category(radar.id()).icdId());
        icds.delete("uploaded-v1");
    }

    @Test
    void aProfileIsSavedForTheIcdAndReloaded() throws IOException {
        TimeFixService.SaveResult saved = timeFix.save("sample-v1", request(statusFix()));

        assertEquals("sample-v1", saved.profile().icdId());
        assertNull(saved.profile().categoryId());
        assertEquals(TestCatalog.CLOCK.millis(), saved.profile().updatedAtMs());
        assertEquals(List.of(), saved.warnings());
        TimeFixService.TimeFixView view = new TestCatalog(dir, SampleIcdMessages.icd()).catalog.timeFix().get("sample-v1");
        assertEquals(saved.profile(), view.profile(), "stored");
        assertNotNull(view.tree());
        assertEquals(List.of(), view.warnings());
        assertEquals(saved.profile(), timeFix.activeProfile("sample-v1"));
    }

    @Test
    void savingValidates() {
        assertEquals(404, assertThrows(ApiException.class, () -> timeFix.save("nope", request(statusFix()))).status());

        ApiException error = assertThrows(ApiException.class, () -> timeFix.save("sample-v1", request(
                new MessageTimeFix(1, null, List.of(new TimeFieldRef("timestampMs", ETimeKind.REGULAR_MILLIS))))));
        assertEquals("TIMEFIX_NO_BASE", error.code());
        assertNull(test.repo.profile("sample-v1"), "nothing saved");

        TimeFixService.SaveResult withWarning = timeFix.save("sample-v1", request(new MessageTimeFix(2,
                new TimeFieldRef("gpsTime", ETimeKind.GPS), List.of(new TimeFieldRef("epochSeconds", ETimeKind.REGULAR_MILLIS)))));
        assertEquals(List.of("TIMEFIX_TYPE_TOO_SMALL"), withWarning.warnings().stream().map(Warning::code).toList());
    }

    @Test
    void eachIcdHasItsOwnProfile() throws IOException {
        icds.upload(json("uploaded-v1", "Uploaded"));
        timeFix.save("sample-v1", request(statusFix()));

        assertNotNull(timeFix.activeProfile("sample-v1"));
        assertNull(timeFix.activeProfile("uploaded-v1"), "another ICD: its own profile, none yet");
        assertNull(timeFix.get("uploaded-v1").profile());
        assertNull(timeFix.activeProfile(null), "no ICD: no time fixing");
    }

    @Test
    void deletingTheIcdDeletesItsProfile() throws IOException {
        icds.upload(json("uploaded-v1", "Uploaded"));
        timeFix.save("uploaded-v1", request(statusFix()));

        icds.delete("uploaded-v1");

        assertNull(test.repo.profile("uploaded-v1"));
        assertTrue(test.store.list("timefix/").isEmpty());
    }

    @Test
    void emptyEntriesAreDropped() {
        TimeFixProfile profile = timeFix.save("sample-v1", request(new MessageTimeFix(2, null, null), statusFix())).profile();

        assertEquals(List.of(1L), profile.messages().stream().map(MessageTimeFix::opcode).toList());
        timeFix.save("sample-v1", request());
        assertNull(timeFix.activeProfile("sample-v1"), "an empty profile fixes nothing");
    }

    @Test
    void profilesSavedPerCategoryMoveToTheirIcd() throws IOException {
        Category radar = category("Radar");
        Category sonar = category("Sonar");
        TimeFixProfile radarProfile = new TimeFixProfile(radar.id(), "sample-v1", 2, List.of(statusFix()));
        TimeFixProfile sonarProfile = new TimeFixProfile(sonar.id(), "sample-v1", 1, List.of());
        legacy(radar.id(), radarProfile); // as stored before profiles belonged to ICDs: keyed by the category
        legacy(sonar.id(), sonarProfile);

        assertEquals(1, timeFix.migrateToIcds());

        assertEquals(radarProfile, test.repo.profile("sample-v1"), "the most recently saved one moved");
        assertNull(test.repo.profile(radar.id()));
        assertEquals(sonarProfile, test.repo.profile(sonar.id()), "the second stays where it was, unused");
        assertEquals(0, timeFix.migrateToIcds(), "once");
        assertEquals(radarProfile, new TestCatalog(dir, SampleIcdMessages.icd()).repo.profile("sample-v1"), "stored");
    }

    /** Writes a profile under a category's id, the way profiles were stored before. */
    private void legacy(String categoryId, TimeFixProfile profile) throws IOException {
        test.store.put("timefix/" + categoryId + ".json", Json.bytes(profile), "application/json");
        test.repo.load();
    }

    private Category category(String name) {
        return test.catalog.taxonomy().createCategory(name, EConnectionMode.TCP_SERVER);
    }

    private static MessageTimeFix statusFix() {
        return new MessageTimeFix(1, new TimeFieldRef("header.sendTime", ETimeKind.LTIME),
                List.of(new TimeFieldRef("timestampMs", ETimeKind.REGULAR_MILLIS)));
    }

    private static TimeFixService.SaveRequest request(MessageTimeFix... messages) {
        return new TimeFixService.SaveRequest(List.of(messages));
    }

    /** The sample ICD's JSON with another id and name. */
    private static byte[] json(String id, String name) throws IOException {
        try (InputStream in = IcdAndTimeFixServiceTest.class.getResourceAsStream("/icd/sample-icd.json")) {
            ObjectNode root = (ObjectNode) Json.MAPPER.readTree(in);
            root.put("id", id).put("name", name);
            return Json.MAPPER.writeValueAsBytes(root);
        }
    }
}
