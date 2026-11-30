package com.pcapplayer.recordManagement.repository;

/**
 * The kinds of catalog documents. In the blob store each document is an object: {@code <prefix><id>.json}, or one
 * fixed key for the single-document kinds (tags, history). In PostgreSQL each is a row keyed by kind and id.
 */
public enum EDocumentKind {
    CATEGORY("categories/"),
    /** A stored capture's metadata ({@code pcaps/{fileId}.json}; the capture itself stays in the blob store). */
    FILE("pcaps/"),
    RECORD("records/"),
    PLAYLIST("playlists/"),
    /** An uploaded ICD, exactly as uploaded. */
    ICD("icds/"),
    ICD_SETTINGS("icdsettings/"),
    EVENT("events/"),
    TIME_FIX("timefix/"),
    TAG_RULES("tagrules/"),
    TAG_JOB("tagjobs/"),
    /** All tags in one document. */
    TAGS(null),
    /** The recent runs in one document, newest first. */
    HISTORY(null);

    /** The single document's id for {@link #TAGS} and {@link #HISTORY}. */
    public static final String SINGLE_ID = "all";

    private final String prefix;

    EDocumentKind(String prefix) {
        this.prefix = prefix;
    }

    /** True for the kinds kept as one document. */
    public boolean single() {
        return prefix == null;
    }

    /** The blob store key of a document. */
    public String key(String id) {
        if (single()) return name().toLowerCase() + ".json";
        return prefix + id + ".json";
    }

    /** The blob store prefix listing this kind's documents (null for single documents). */
    public String prefix() {
        return prefix;
    }
}
