package com.pcapplayer.web.routes;

import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.pcapProcessing.script.EConnectionMode;
import com.pcapplayer.persistence.FileCache;
import com.pcapplayer.recordManagement.model.PcapFile;
import com.pcapplayer.recordManagement.service.CatalogService;
import com.pcapplayer.recordManagement.service.PlaylistService;
import com.pcapplayer.recordManagement.service.RecordDecodeService;
import com.pcapplayer.recordManagement.service.RecordService;
import com.pcapplayer.recordManagement.service.RelevantPartsService;
import com.pcapplayer.recordManagement.service.TaxonomyService;
import com.pcapplayer.web.Http;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Records, files, categories, tags, saved playlists and history. */
public final class CatalogRoutes {

    record NameBody(String name) {
    }

    record CategoryBody(String name, EConnectionMode mode) {
    }

    record MergeBody(String intoId) {
    }

    private CatalogRoutes() {
    }

    public static void mount(Router router, Http http, CatalogService catalog, FileCache cache) {
        router.get("/api/catalog").handler(context -> http.blocking(context, catalog::catalog));
        router.get("/api/history").handler(context -> http.blocking(context, catalog::history));
        mountRecords(router, http, catalog.records(), cache);
        mountDecoding(router, http, catalog.decoding());
        router.get("/api/records/track-counts").handler(context -> http.blocking(context, () -> catalog.tracks().counts()));
        router.get("/api/records/:id/tracks-timeline").handler(context -> http.blocking(context, () ->
                catalog.trackTimeline().timeline(id(context), intParam(context, "bins"))));
        router.get("/api/records/:id/busiest").handler(context -> http.blocking(context, () ->
                catalog.trackTimeline().busiest(id(context), doubleParam(context, "minutes"))));
        router.post("/api/relevant-parts").handler(context -> http.blocking(context, () ->
                catalog.relevantParts().find(Http.body(context, RelevantPartsService.Request.class))));
        mountTaxonomy(router, http, catalog.taxonomy());
        mountPlaylists(router, http, catalog.playlists());
    }

    private static void mountRecords(Router router, Http http, RecordService records, FileCache cache) {
        router.get("/api/files/:id/summary").handler(context -> http.blocking(context, () -> records.fileSummary(id(context))));
        router.post("/api/preview").handler(context -> http.blocking(context, () ->
                records.preview(Http.body(context, RecordService.Draft.class))));
        router.post("/api/records").handler(context -> http.blockingCreated(context, () ->
                records.create(Http.body(context, RecordService.CreateRequest.class))));
        router.get("/api/records/search").handler(context -> http.blocking(context, () -> records.searchTagged(
                context.queryParams().get("categoryId"), context.queryParams().get("rule"), context.queryParams().get("opcode"),
                longParam(context, "minCount"))));
        router.post("/api/records/tags").handler(context -> http.blocking(context, () ->
                Map.of("updated", records.retag(Http.body(context, RecordService.RetagRequest.class)))));
        router.put("/api/records/:id").handler(context -> http.blocking(context, () ->
                records.update(id(context), Http.body(context, RecordService.UpdateRequest.class))));
        router.post("/api/records/:id/split-ports").handler(context -> http.blocking(context, () ->
                records.splitByPort(id(context), Http.body(context, RecordService.SplitRequest.class))));
        router.delete("/api/records/:id").handler(context -> http.blockingVoid(context, () -> records.delete(id(context))));
        router.get("/api/records/:id/download").handler(context -> download(context, records, cache));
    }

    /** Debug: {@code GET /api/records/:id/decode?limit=N&opcode=X&icd=ID} (icd defaults to the category's). */
    private static void mountDecoding(Router router, Http http, RecordDecodeService decoding) {
        router.get("/api/records/:id/decode").handler(context -> http.blocking(context, () -> decoding.decode(id(context),
                intParam(context, "limit"), context.request().getParam("opcode"), context.request().getParam("icd"))));
        router.post("/api/records/detect-icd").handler(context -> http.blocking(context, () ->
                decoding.detect(Http.body(context, RecordDecodeService.DetectRequest.class))));
    }

    private static Integer intParam(RoutingContext context, String name) {
        String value = context.request().getParam(name);
        if (value == null || value.isBlank()) return null;

        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            throw ApiException.badRequest("INVALID_PARAM", name + " must be an integer");
        }
    }

    private static Double doubleParam(RoutingContext context, String name) {
        String value = context.request().getParam(name);
        if (value == null || value.isBlank()) return null;

        try {
            return Double.parseDouble(value.trim());
        } catch (NumberFormatException e) {
            throw ApiException.badRequest("INVALID_PARAM", name + " must be a number");
        }
    }

    private static Long longParam(RoutingContext context, String name) {
        Integer value = intParam(context, name);
        return value == null ? null : value.longValue();
    }

    /** Streams the record's capture file as an attachment named like the original upload. */
    private static void download(RoutingContext context, RecordService records, FileCache cache) {
        context.vertx().executeBlocking(() -> {
            PcapFile file = records.fileOfRecord(id(context));
            return Map.entry(file.originalName(), cache.get(file.objectKey()));
        }, false).onComplete(result -> {
            if (result.failed()) {
                Http.error(context, result.cause());
                return;
            }
            String name = URLEncoder.encode(result.result().getKey(), StandardCharsets.UTF_8).replace("+", "%20");
            context.response()
                    .putHeader("content-type", "application/octet-stream")
                    .putHeader("content-disposition", "attachment; filename*=UTF-8''" + name)
                    .sendFile(result.result().getValue().toString());
        });
    }

    private static void mountTaxonomy(Router router, Http http, TaxonomyService taxonomy) {
        router.post("/api/categories").handler(context -> http.blockingCreated(context, () -> {
            CategoryBody body = Http.body(context, CategoryBody.class);
            return taxonomy.createCategory(body.name(), body.mode());
        }));
        router.put("/api/categories/:id").handler(context -> http.blocking(context, () ->
                taxonomy.renameCategory(id(context), Http.body(context, NameBody.class).name())));
        router.get("/api/categories/:id/usage").handler(context -> http.blocking(context, () ->
                Map.of("records", taxonomy.categoryUsage(id(context)))));
        router.delete("/api/categories/:id").handler(context -> http.blockingVoid(context, () ->
                taxonomy.deleteCategory(id(context), context.queryParams().get("moveTo"))));

        router.post("/api/tags").handler(context -> http.blockingCreated(context, () ->
                taxonomy.createTag(Http.body(context, NameBody.class).name())));
        router.put("/api/tags/:id").handler(context -> http.blocking(context, () ->
                taxonomy.renameTag(id(context), Http.body(context, NameBody.class).name())));
        router.post("/api/tags/:id/merge").handler(context -> http.blocking(context, () ->
                taxonomy.mergeTag(id(context), Http.body(context, MergeBody.class).intoId())));
        router.delete("/api/tags/:id").handler(context -> http.blockingVoid(context, () -> taxonomy.deleteTag(id(context))));
    }

    private static void mountPlaylists(Router router, Http http, PlaylistService playlists) {
        router.post("/api/playlists").handler(context -> http.blockingCreated(context, () ->
                playlists.create(Http.body(context, PlaylistService.PlaylistRequest.class))));
        router.put("/api/playlists/:id").handler(context -> http.blocking(context, () ->
                playlists.update(id(context), Http.body(context, PlaylistService.PlaylistRequest.class))));
        router.delete("/api/playlists/:id").handler(context -> http.blockingVoid(context, () -> playlists.delete(id(context))));
    }

    private static String id(RoutingContext context) {
        return context.pathParam("id");
    }
}
