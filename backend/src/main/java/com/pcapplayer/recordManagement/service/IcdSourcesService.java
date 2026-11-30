package com.pcapplayer.recordManagement.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pcapplayer.common.Json;
import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.icd.loading.IcdLoadException;
import com.pcapplayer.icd.loading.IcdProblem;
import com.pcapplayer.icd.loading.JsonIcdLoader;
import com.pcapplayer.icdConverter.IcdConverter;
import com.pcapplayer.icdConverter.SourceInspector;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.ProviderNotFoundException;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipException;

/**
 * ICDs from the GwMessenger sources, in the GUI: a sources jar (or zip of .java files) is read in place with the ICD
 * converter (tools/icd-converter). {@link #inspect} lists its classes, to choose the header and an opcode per message;
 * {@link #convert} turns it into annotation-style ICD JSON and checks it with the ICD loader, without storing it. The
 * JSON is then saved like any uploaded ICD ({@link IcdService#upload}): in the catalog, so in PostgreSQL when there is one.
 * Nothing is kept between the calls, so any pod can answer each of them.
 */
public class IcdSourcesService {

    /** A jar with more .java files than this is refused. */
    static final int MAX_JAVA_FILES = 20_000;

    /** ... or with more uncompressed .java bytes than this (a guard against zip bombs). */
    static final long MAX_JAVA_BYTES = 200L * 1024 * 1024;

    /** The jar's classes and enums, and files the parser could not read. */
    public record SourcesView(int javaFiles, List<SourceInspector.ClassInfo> classes, List<String> warnings) {
    }

    /**
     * @param sources the sources jar, base64
     * @param config  the converter's config: id, name, header {class, opcodeField, lengthField, lengthIncludesHeader},
     *                messages [{opcode, class}] (and any other root or header key the ICD loader accepts)
     */
    public record ConvertRequest(String sources, Map<String, Object> config) {
    }

    /**
     * The converted ICD, not stored yet.
     *
     * @param json     the ICD JSON, to save with {@code POST /api/icds}
     * @param warnings what the converter skipped or cut short
     * @param problems why the ICD loader refuses it (empty = it can be saved)
     * @param replaces an uploaded ICD with this id exists and is replaced on save
     */
    public record ConvertResult(String id, String name, int messageCount, String json, List<String> warnings, List<IcdProblem> problems,
                                boolean replaces) {
    }

    private final IcdService icds;

    IcdSourcesService(IcdService icds) {
        this.icds = icds;
    }

    public SourcesView inspect(byte[] jar) {
        return withSources(jar, (root, javaFiles) -> {
            SourceInspector.Inspection inspection = SourceInspector.inspect(root);
            return new SourcesView(javaFiles, inspection.classes(), inspection.warnings());
        });
    }

    public ConvertResult convert(ConvertRequest request) {
        if (request == null || request.sources() == null || request.sources().isBlank()) {
            throw ApiException.badRequest("SOURCES_REQUIRED", "Send the sources jar");
        }
        JsonNode config = checkedConfig(request.config());
        byte[] jar;

        try {
            jar = Base64.getDecoder().decode(request.sources());
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("SOURCES_NOT_A_JAR", "The sources are not base64");
        }
        IcdConverter.Result result = withSources(jar, (root, javaFiles) -> IcdConverter.convert(root, config));
        String json = pretty(result.icd());
        List<IcdProblem> problems = List.of();

        try {
            JsonIcdLoader.load(json.getBytes(StandardCharsets.UTF_8));
        } catch (IcdLoadException e) {
            problems = e.problems();
        }
        String id = config.path("id").asText();
        IcdService.IcdSummary existing = icds.list().stream().filter(summary -> summary.id().equals(id)).findFirst().orElse(null);

        if (existing != null && existing.source() == IcdService.ESource.JAVA) {
            problems = Stream.concat(problems.stream(), Stream.of(new IcdProblem("$.id", "\"" + id + "\" is a built-in ICD; choose another id")))
                    .toList();
        }
        return new ConvertResult(id, config.path("name").asText(), config.path("messages").size(), json, result.warnings(), problems,
                existing != null && existing.source() == IcdService.ESource.JSON);
    }

    private static String pretty(JsonNode icd) {
        try {
            return Json.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(icd);
        } catch (JsonProcessingException e) {
            throw ApiException.internal("ICD_CONVERT_FAILED", ApiException.reason(e), "Cannot write the converted ICD");
        }
    }

    /** The config as the converter needs it: an id, a name, a header class and at least one message class. */
    private static JsonNode checkedConfig(Map<String, Object> config) {
        JsonNode node = config == null ? Json.MAPPER.createObjectNode() : Json.MAPPER.valueToTree(config);
        if (node instanceof ObjectNode object) object.remove(List.of("format", "classes", "enums"));
        String missing = node.path("id").asText("").isBlank() ? "id"
                : node.path("name").asText("").isBlank() ? "name"
                : node.path("header").path("class").asText("").isBlank() ? "header.class"
                : node.path("header").path("opcodeField").asText("").isBlank() ? "header.opcodeField"
                : node.path("messages").isEmpty() ? "messages" : null;
        if (missing != null) throw ApiException.unprocessable("ICD_CONFIG_INVALID", Map.of("field", missing), "The config needs " + missing);
        return node;
    }

    /** What to do with the jar's root folder, read in place. */
    @FunctionalInterface
    private interface SourcesWork<T> {
        T apply(Path root, int javaFiles) throws IOException;
    }

    /** Opens the jar as a zip file system (nothing extracted), checks it holds a sane amount of .java, and runs {@code work}. */
    private static <T> T withSources(byte[] jar, SourcesWork<T> work) {
        if (jar == null || jar.length == 0) throw ApiException.badRequest("SOURCES_REQUIRED", "Send the sources jar");
        Path file = null;

        try {
            file = Files.createTempFile("icd-sources", ".jar");
            Files.write(file, jar);

            try (FileSystem zip = FileSystems.newFileSystem(URI.create("jar:" + file.toUri()), Map.of())) {
                Path root = zip.getPath("/");
                int javaFiles = checkSize(root);
                return work.apply(root, javaFiles);
            }
        } catch (ZipException | ProviderNotFoundException e) {
            throw ApiException.badRequest("SOURCES_NOT_A_JAR", "The file is not a jar or zip");
        } catch (IOException e) {
            throw ApiException.internal("SOURCES_READ_FAILED", ApiException.reason(e), "Cannot read the sources jar");
        } finally {
            deleteQuietly(file);
        }
    }

    private static int checkSize(Path root) throws IOException {
        List<Path> javaFiles;

        try (Stream<Path> files = Files.walk(root)) {
            javaFiles = files.filter(path -> path.toString().endsWith(".java")).toList();
        }
        if (javaFiles.isEmpty()) throw ApiException.unprocessable("SOURCES_NO_JAVA", "The jar has no .java files: upload the sources jar");
        long bytes = 0;

        for (Path path : javaFiles) {
            bytes += Files.size(path);
        }

        if (javaFiles.size() > MAX_JAVA_FILES || bytes > MAX_JAVA_BYTES) {
            throw ApiException.unprocessable("SOURCES_TOO_LARGE", Map.of("files", javaFiles.size(), "maxFiles", MAX_JAVA_FILES,
                    "megabytes", bytes / (1024 * 1024), "maxMegabytes", MAX_JAVA_BYTES / (1024 * 1024)), "The sources jar is too large");
        }
        return javaFiles.size();
    }

    private static void deleteQuietly(Path file) {
        if (file == null) return;

        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // a temp file
        }
    }
}
