package com.pcapplayer.icd.profile;

import java.util.List;

/**
 * The time-fix settings of one ICD: which fields of which messages to rewrite at send time.
 *
 * @param categoryId the category it was made for, in profiles from before they belonged to ICDs; null now
 * @param icdId      the ICD the paths refer to (the profile's key)
 */
public record TimeFixProfile(String categoryId, String icdId, long updatedAtMs, List<MessageTimeFix> messages) {
}
