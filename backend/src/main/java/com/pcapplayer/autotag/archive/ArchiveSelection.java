package com.pcapplayer.autotag.archive;

import java.util.List;

/**
 * Which archive objects a run takes: real files (not empty, not folder markers) whose time falls in the span (when
 * there is one). The time is the one in the file name when a {@link FileNameTime} pattern is set and the name holds
 * it, else S3 LastModified.
 */
public final class ArchiveSelection {

    private ArchiveSelection() {
    }

    /** @param span null = no time filter */
    public static List<ArchiveObject> filter(List<ArchiveObject> objects, TimeSpan span) {
        return filter(objects, span, null);
    }

    /**
     * @param span  null = no time filter
     * @param names null = LastModified only
     */
    public static List<ArchiveObject> filter(List<ArchiveObject> objects, TimeSpan span, FileNameTime names) {
        return objects.stream()
                .filter(ArchiveSelection::isFile)
                .filter(object -> span == null || span.contains(FileNameTime.timeUs(object, names)))
                .toList();
    }

    /** Empty objects and "folder/" markers are not files. */
    public static boolean isFile(ArchiveObject object) {
        return object.size() > 0 && !object.key().endsWith("/");
    }
}
