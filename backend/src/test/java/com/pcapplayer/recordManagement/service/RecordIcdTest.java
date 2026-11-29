package com.pcapplayer.recordManagement.service;

import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.icd.model.IcdSettings;
import com.pcapplayer.pcapProcessing.script.EConnectionMode;
import com.pcapplayer.recordManagement.model.Category;
import com.pcapplayer.recordManagement.model.Record;
import com.pcapplayer.recordManagement.repository.CatalogRepository;
import com.pcapplayer.persistence.filesystem.FileSystemBlobStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** A record's own ICD, overriding its category's, and the settings of an ICD. */
class RecordIcdTest {

    @TempDir
    Path dir;

    private CatalogFixture test;
    private IcdService icds;

    @BeforeEach
    void setUp() throws IOException {
        test = new CatalogFixture(dir);
        icds = test.catalog.icds();

        try (InputStream in = RecordIcdTest.class.getResourceAsStream("/icd/sample-icd.json")) {
            icds.upload(in.readAllBytes()); // "sample-v1": Status 0x0001, Track 0x0002
        }
    }

    @Test
    void aRecordsOwnIcdOverridesItsCategorys() throws IOException {
        Category category = test.category("Radar", EConnectionMode.UDP_SERVER);
        Record record = test.record("r1", category, List.of());
        assertNull(record.effectiveIcdId(category), "neither has one");

        assertEquals(1, icds.setRecordsIcd(new IcdService.RecordsIcdRequest(List.of(record.id(), "deleted"), "sample-v1")));
        Record saved = test.repo.record(record.id());
        assertEquals("sample-v1", saved.icdId());
        assertEquals("sample-v1", saved.effectiveIcdId(category));
        assertEquals("sample-v1", reload().record(record.id()).icdId(), "stored");
        assertEquals(1, icds.list().get(0).recordCount());

        assertEquals("ICD_IN_USE_BY_RECORDS", assertThrows(ApiException.class, () -> icds.delete("sample-v1")).code());

        icds.setRecordsIcd(new IcdService.RecordsIcdRequest(List.of(record.id()), " "));
        assertNull(test.repo.record(record.id()).icdId(), "blank = back to the category's");
        Category withIcd = icds.setCategoryIcd(category.id(), "sample-v1");
        assertEquals("sample-v1", test.repo.record(record.id()).effectiveIcdId(withIcd));
    }

    @Test
    void anUnknownIcdIsRefused() {
        Record record = test.record("r1", test.category("Radar", EConnectionMode.UDP_SERVER), List.of());

        assertEquals(404, assertThrows(ApiException.class,
                () -> icds.setRecordsIcd(new IcdService.RecordsIcdRequest(List.of(record.id()), "nope"))).status());
        assertEquals("RECORDS_REQUIRED", assertThrows(ApiException.class,
                () -> icds.setRecordsIcd(new IcdService.RecordsIcdRequest(List.of(), "sample-v1"))).code());
    }

    @Test
    void settingsAreValidatedAndStored() throws IOException {
        assertEquals(IcdSettings.empty("sample-v1"), icds.settings("sample-v1"));

        IcdSettings saved = icds.saveSettings("sample-v1", new IcdService.SettingsRequest(" 10.0.0.5 ", 5100, List.of(1L, 1L), null, null));

        assertEquals(new IcdSettings("sample-v1", "10.0.0.5", 5100, List.of(1L), null, null), saved);
        assertEquals(saved, reload().icdSettings("sample-v1"));
        assertEquals(saved, icds.list().get(0).settings());
        assertEquals("ICD_SETTINGS_INVALID", assertThrows(ApiException.class,
                () -> icds.saveSettings("sample-v1", new IcdService.SettingsRequest(null, 70000, List.of(), null, null))).code());
        assertEquals("ICD_SETTINGS_INVALID", assertThrows(ApiException.class,
                () -> icds.saveSettings("sample-v1", new IcdService.SettingsRequest(null, null, List.of(9L), null, null))).code());

        icds.delete("sample-v1");
        assertNull(reload().icdSettings("sample-v1"), "deleted with the ICD");
    }

    private CatalogRepository reload() throws IOException {
        CatalogRepository repo = new CatalogRepository(new FileSystemBlobStore(dir.resolve("store")), 10);
        repo.load();
        return repo;
    }
}
