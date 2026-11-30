package com.pcapplayer.autotag.job;

/** What a job's files are checked for. */
public enum EJobPurpose {

    /** Auto-tagging: the category's rules; matching files are saved and tagged with the rules they matched. */
    TAG,

    /**
     * Building an event: files whose capture overlaps the event's time range and has relevant data there (any message
     * that is not a keep-alive) are saved as records cut to that range, so they can be added to the event.
     */
    EVENT_SCAN
}
