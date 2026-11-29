package com.pcapplayer.autotag.archive;

import com.pcapplayer.errorHandling.ApiException;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads when a capture was taken from its file name, by a {@link DateTimeFormatter} pattern such as
 * {@code yyyy-MM-dd_HH-mm-ss} (in {@code radar_2026-11-03_14-05-00.pcap}) in a time zone (Israel time by default).
 * The pattern may appear anywhere in the name; the first place it parses wins. Pattern letters: {@code y M d H m s S}
 * (each letter run is that many digits, {@code yyyy} four), anything else is literal ({@code 'T'} quoting allowed).
 * Archive files are written when a capture ends, so their S3 LastModified can be far from the capture's time; a
 * time in the name is the real one.
 */
public final class FileNameTime {

    public static final String DEFAULT_ZONE = "Asia/Jerusalem";
    private static final String LETTERS = "yMdHmsS";

    private final String pattern;
    private final DateTimeFormatter formatter;
    private final Pattern search;
    private final ZoneId zone;

    private FileNameTime(String pattern, DateTimeFormatter formatter, Pattern search, ZoneId zone) {
        this.pattern = pattern;
        this.formatter = formatter;
        this.search = search;
        this.zone = zone;
    }

    /**
     * @param pattern null or blank = no time from names (null is returned)
     * @param zone    null or blank = Israel time
     * @throws ApiException 422 INVALID_FILE_NAME_PATTERN for a pattern or zone that cannot be used
     */
    public static FileNameTime of(String pattern, String zone) {
        if (pattern == null || pattern.isBlank()) return null;
        String trimmed = pattern.trim();
        ZoneId zoneId;

        try {
            zoneId = ZoneId.of(zone == null || zone.isBlank() ? DEFAULT_ZONE : zone.trim());
        } catch (DateTimeException e) {
            throw invalid(trimmed, "unknown time zone " + zone);
        }
        StringBuilder regex = new StringBuilder();
        boolean hasYear = false;
        boolean hasDay = false;
        int i = 0;

        while (i < trimmed.length()) {
            char c = trimmed.charAt(i);

            if (c == '\'') {
                int end = trimmed.indexOf('\'', i + 1);
                if (end < 0) throw invalid(trimmed, "unclosed quote");
                regex.append(Pattern.quote(trimmed.substring(i + 1, end)));
                i = end + 1;
            } else if (LETTERS.indexOf(c) >= 0) {
                int run = i;
                while (run < trimmed.length() && trimmed.charAt(run) == c) run++;
                regex.append("\\d{").append(run - i).append('}');
                hasYear |= c == 'y';
                hasDay |= c == 'd';
                i = run;
            } else if (Character.isLetter(c)) {
                throw invalid(trimmed, "unsupported letter " + c);
            } else {
                regex.append(Pattern.quote(String.valueOf(c)));
                i++;
            }
        }
        if (!hasYear || !hasDay) throw invalid(trimmed, "needs at least the year (yyyy) and day (dd)");
        DateTimeFormatter formatter;

        try {
            formatter = new DateTimeFormatterBuilder().appendPattern(trimmed.replace("yyyy", "uuuu"))
                    .parseDefaulting(ChronoField.HOUR_OF_DAY, 0)
                    .toFormatter();
        } catch (IllegalArgumentException e) {
            throw invalid(trimmed, e.getMessage());
        }
        return new FileNameTime(trimmed, formatter, Pattern.compile(regex.toString()), zoneId);
    }

    /** The capture time in the file name, epoch µs; null when the name holds none. */
    public Long parseUs(String fileName) {
        Matcher matcher = search.matcher(fileName);
        int from = 0;

        while (from <= fileName.length() && matcher.find(from)) {
            try {
                LocalDateTime local = LocalDateTime.parse(matcher.group(), formatter);
                return ChronoUnit.MICROS.between(Instant.EPOCH, local.atZone(zone).toInstant());
            } catch (DateTimeException e) {
                from = matcher.start() + 1; // not a real date here (month 13): try further on
            }
        }
        return null;
    }

    /** When the object's capture was taken: the time in its name, else its LastModified. */
    public static long timeUs(ArchiveObject object, FileNameTime names) {
        Long named = names == null ? null : names.parseUs(object.fileName());
        return named != null ? named : object.lastModifiedUs();
    }

    public String pattern() {
        return pattern;
    }

    public ZoneId zone() {
        return zone;
    }

    private static ApiException invalid(String pattern, String reason) {
        return ApiException.unprocessable("INVALID_FILE_NAME_PATTERN", Map.of("pattern", pattern, "reason", reason),
                "Cannot read times with the pattern " + pattern + ": " + reason);
    }
}
