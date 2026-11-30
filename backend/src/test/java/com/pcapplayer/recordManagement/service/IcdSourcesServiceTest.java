package com.pcapplayer.recordManagement.service;

import com.pcapplayer.common.Json;
import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.icdConverter.SourceInspector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ICDs from a GwMessenger sources jar: the skill's first example packed into a jar, inspected, converted and saved. */
class IcdSourcesServiceTest {

    /** Tests run in backend/. */
    private static final Path BASIC = Path.of("..", "skills", "icd-from-annotations", "examples", "01-basic", "input");

    @TempDir
    Path dir;

    private CatalogFixture fixture;
    private IcdSourcesService sources;
    private byte[] jar;

    @BeforeEach
    void setUp() throws IOException {
        fixture = new CatalogFixture(dir);
        sources = fixture.catalog.icdSources();
        jar = jar(Map.of("com/example/msg/Header.java", Files.readAllBytes(BASIC.resolve("Header.java")),
                "com/example/msg/Msg.java", Files.readAllBytes(BASIC.resolve("Msg.java")),
                "META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8)));
    }

    private static byte[] jar(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> config() throws IOException {
        return Json.read(Files.readAllBytes(BASIC.resolve("icd-config.json")), LinkedHashMap.class);
    }

    @Test
    void inspectingListsTheClassesToChooseFrom() {
        IcdSourcesService.SourcesView view = sources.inspect(jar);

        assertEquals(2, view.javaFiles());
        assertEquals(List.of("Header", "Msg"), view.classes().stream().map(SourceInspector.ClassInfo::name).toList());
        assertTrue(view.classes().get(0).fields().stream().anyMatch(field -> field.name().equals("msgType")));
    }

    @Test
    void convertingGivesAnIcdTheLoaderAcceptsAndSavingStoresIt() throws IOException {
        IcdSourcesService.ConvertResult converted = sources.convert(new IcdSourcesService.ConvertRequest(
                Base64.getEncoder().encodeToString(jar), config()));

        assertEquals("example-basic", converted.id());
        assertEquals(1, converted.messageCount());
        assertEquals(List.of(), converted.problems());
        assertFalse(converted.replaces());

        fixture.catalog.icds().upload(converted.json().getBytes(StandardCharsets.UTF_8));
        assertEquals("example-basic", fixture.catalog.icds().find("example-basic").id());
        assertTrue(sources.convert(new IcdSourcesService.ConvertRequest(Base64.getEncoder().encodeToString(jar), config())).replaces(),
                "a new version of the jar replaces the saved ICD");
    }

    @Test
    void badJarsAndConfigsAreRefused() throws IOException {
        assertEquals("SOURCES_NOT_A_JAR", assertThrows(ApiException.class, () -> sources.inspect("not a zip".getBytes())).code());
        assertEquals("SOURCES_NO_JAVA", assertThrows(ApiException.class,
                () -> sources.inspect(jar(Map.of("com/example/Msg.class", new byte[]{1, 2, 3})))).code());
        Map<String, Object> noHeader = config();
        noHeader.remove("header");
        assertEquals("ICD_CONFIG_INVALID", assertThrows(ApiException.class, () -> sources.convert(new IcdSourcesService.ConvertRequest(
                Base64.getEncoder().encodeToString(jar), noHeader))).code());
    }
}
