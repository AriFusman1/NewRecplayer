package com.pcapplayer.recordManagement.service;

/** How a record looks in an event's time range. Sorted from most to least relevant. */
public enum ERelevance {
    /** At least one message that is not a keep-alive. */
    RELEVANT,
    /** Only keep-alive messages. */
    ONLY_KEEPALIVE,
    /** No ICD of its own, none from its category, and none could be detected. */
    NO_ICD,
    /** No message decoded in the range. */
    NO_DATA_IN_RANGE
}
