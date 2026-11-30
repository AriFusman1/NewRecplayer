package com.pcapplayer.recordManagement.service;

import com.pcapplayer.errorHandling.ApiException;
import com.pcapplayer.pcapProcessing.script.EConnectionMode;
import com.pcapplayer.recordManagement.model.Category;
import com.pcapplayer.recordManagement.model.Tag;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.pcapplayer.recordManagement.service.CatalogSupport.nameExists;
import static com.pcapplayer.recordManagement.service.CatalogSupport.nameTaken;
import static com.pcapplayer.recordManagement.service.CatalogSupport.requireName;
import static com.pcapplayer.recordManagement.service.CatalogSupport.requireSameMode;
import static com.pcapplayer.recordManagement.service.CatalogSupport.writeToStorage;

/** Categories (each with a fixed connection mode) and global tags. */
public class TaxonomyService {

    private final CatalogSupport catalog;
    private final RecordService records;

    TaxonomyService(CatalogSupport catalog, RecordService records) {
        this.catalog = catalog;
        this.records = records;
    }

    // ------------------------------------------------------------------ categories

    public Category createCategory(String name, EConnectionMode mode) {
        String trimmedName = requireName(name);
        if (mode == null) throw ApiException.unprocessable("MODE_REQUIRED", "Connection mode is required");

        return catalog.mutate(() -> {
            checkCategoryName(trimmedName, null);
            Category category = new Category(UUID.randomUUID().toString(), trimmedName, mode, System.currentTimeMillis(), null);
            writeToStorage(() -> catalog.repo.putCategory(category));
            return category;
        });
    }

    /** Only the name can change; the mode is fixed. */
    public Category renameCategory(String id, String name) {
        String trimmedName = requireName(name);

        return catalog.mutate(() -> {
            Category old = catalog.requireCategory(id);
            checkCategoryName(trimmedName, id);
            Category category = new Category(id, trimmedName, old.mode(), old.createdAtMs(), old.icdId(), old.sensors());
            writeToStorage(() -> catalog.repo.putCategory(category));
            return category;
        });
    }

    /**
     * Archive sensors to categories: each "server:port" key joins its category and leaves any other one.
     *
     * @param sensors sensor key → category id
     */
    public void mapSensors(Map<String, String> sensors) {
        if (sensors == null || sensors.isEmpty()) return;

        catalog.mutate(() -> {
            for (String categoryId : sensors.values()) {
                catalog.requireCategory(categoryId);
            }

            for (Category category : catalog.repo.categories()) {
                List<String> kept = new ArrayList<>(category.sensors().stream().filter(key -> !sensors.containsKey(key)).toList());

                sensors.forEach((key, categoryId) -> {
                    if (categoryId.equals(category.id()) && !kept.contains(key)) kept.add(key);
                });
                if (kept.equals(category.sensors())) continue;
                Category updated = category.withSensors(kept);
                writeToStorage(() -> catalog.repo.putCategory(updated));
            }
        });
    }

    /** The category an archive sensor ("server:port") belongs to, or null. */
    public Category categoryOfSensor(String key) {
        return catalog.repo.categories().stream().filter(category -> category.sensors().contains(key)).findFirst().orElse(null);
    }

    public int categoryUsage(String id) {
        catalog.requireCategory(id);
        return records.countInCategory(id);
    }

    /**
     * Deletes the category, its time-fix profile and its auto-tagging rules. Its records move to {@code moveToId} (a category
     * with the same mode, whose own profile then applies to them), or, when that is null, are deleted
     * together with any pcap files no longer used. Tags are global and stay.
     */
    public void deleteCategory(String id, String moveToId) {
        catalog.mutate(() -> {
            Category category = catalog.requireCategory(id);

            if (moveToId == null) {
                records.deleteAllInCategory(id);
            } else {
                if (moveToId.equals(id)) throw ApiException.unprocessable("MOVE_TO_SAME", "Choose another category");
                requireSameMode(category, catalog.requireCategory(moveToId));
                records.moveAllInCategory(id, moveToId);
            }

            writeToStorage(() -> {
                catalog.repo.deleteProfile(id);
                catalog.repo.deleteTagRules(id);
                catalog.repo.deleteCategory(id);
            });
        });
    }

    private void checkCategoryName(String name, String exceptId) {
        if (nameTaken(catalog.repo.categories(), Category::name, Category::id, name, exceptId)) {
            throw nameExists("CATEGORY_EXISTS", name, "Category exists");
        }
    }

    // ------------------------------------------------------------------ tags

    public Tag createTag(String name) {
        String trimmedName = requireName(name);

        return catalog.mutate(() -> {
            checkTagName(trimmedName, null);
            Tag tag = new Tag(UUID.randomUUID().toString(), trimmedName);
            List<Tag> all = catalog.repo.tags();
            all.add(tag);
            writeToStorage(() -> catalog.repo.saveTags(all));
            return tag;
        });
    }

    /**
     * The ids of the tags with these names, creating the missing ones (names compared ignoring case).
     * Auto-tagging puts the names of the matched rules on records this way.
     */
    public List<String> ensureTags(List<String> names) {
        return catalog.mutate(() -> {
            List<Tag> all = catalog.repo.tags();
            List<String> ids = new ArrayList<>();
            boolean added = false;

            for (String name : names) {
                String trimmedName = requireName(name);
                Tag tag = all.stream().filter(existing -> existing.name().equalsIgnoreCase(trimmedName)).findFirst().orElse(null);

                if (tag == null) {
                    tag = new Tag(UUID.randomUUID().toString(), trimmedName);
                    all.add(tag);
                    added = true;
                }
                if (!ids.contains(tag.id())) ids.add(tag.id());
            }
            if (added) writeToStorage(() -> catalog.repo.saveTags(all));
            return ids;
        });
    }

    public Tag renameTag(String id, String name) {
        String trimmedName = requireName(name);

        return catalog.mutate(() -> {
            List<Tag> all = catalog.repo.tags();
            int i = indexOfTag(all, id);
            checkTagName(trimmedName, id);
            Tag tag = new Tag(id, trimmedName);
            all.set(i, tag);
            writeToStorage(() -> catalog.repo.saveTags(all));
            return tag;
        });
    }

    /** Deletes the tag and removes it from every record. */
    public void deleteTag(String id) {
        catalog.mutate(() -> {
            List<Tag> all = catalog.repo.tags();
            all.remove(indexOfTag(all, id));
            records.removeTagEverywhere(id);
            writeToStorage(() -> catalog.repo.saveTags(all));
        });
    }

    /** Replaces the tag with {@code intoId} on every record (once each), then deletes it. */
    public Tag mergeTag(String id, String intoId) {
        return catalog.mutate(() -> {
            List<Tag> all = catalog.repo.tags();
            int i = indexOfTag(all, id);
            Tag into = all.get(indexOfTag(all, intoId));
            if (id.equals(intoId)) throw ApiException.unprocessable("MERGE_INTO_SAME", "Choose another tag");
            records.replaceTagEverywhere(id, intoId);
            all.remove(i);
            writeToStorage(() -> catalog.repo.saveTags(all));
            return into;
        });
    }

    /** Tag names are unique among all tags. */
    private void checkTagName(String name, String exceptId) {
        if (nameTaken(catalog.repo.tags(), Tag::name, Tag::id, name, exceptId)) {
            throw nameExists("TAG_EXISTS", name, "Tag exists");
        }
    }

    private static int indexOfTag(List<Tag> all, String id) {
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).id().equals(id)) return i;
        }
        throw ApiException.notFound("Tag");
    }
}
