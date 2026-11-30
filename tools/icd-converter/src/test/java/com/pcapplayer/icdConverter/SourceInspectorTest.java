package com.pcapplayer.icdConverter;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Listing the classes of a sources folder, for the GUI that writes the converter's config. */
class SourceInspectorTest {

    private static final Path BASIC = Path.of("..", "..", "skills", "icd-from-annotations", "examples", "01-basic", "input");

    @Test
    void listsTheClassesWithTheirFieldsAndOrdinals() throws Exception {
        SourceInspector.Inspection inspection = SourceInspector.inspect(BASIC);

        assertEquals(List.of("Header", "Msg"), inspection.classes().stream().map(SourceInspector.ClassInfo::name).toList());
        SourceInspector.ClassInfo header = inspection.classes().get(0);
        assertTrue(header.binaryData());
        assertFalse(header.isEnum());
        assertEquals("msgType", header.fields().get(0).name());
        assertEquals(0, header.fields().get(0).ordinal());
        assertEquals(List.of(), inspection.warnings());
    }

    @Test
    void readsASourcesJarInPlace() throws Exception {
        Path jar = Files.createTempFile("sources", ".jar");

        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (String name : List.of("Header.java", "Msg.java")) {
                zip.putNextEntry(new ZipEntry("com/example/" + name));
                zip.write(Files.readAllBytes(BASIC.resolve(name)));
                zip.closeEntry();
            }
        }

        try (FileSystem zip = FileSystems.newFileSystem(URI.create("jar:" + jar.toUri()), Map.of())) {
            Path root = zip.getPath("/");

            assertEquals(2, SourceInspector.inspect(root).classes().size());
            IcdConverter.Result result = IcdConverter.convert(root, IcdConverter.MAPPER.readTree(BASIC.resolve("icd-config.json").toFile()));
            assertTrue(result.icd().path("classes").has("Msg"), "the converter reads the jar too");
        } finally {
            Files.deleteIfExists(jar);
        }
    }
}
