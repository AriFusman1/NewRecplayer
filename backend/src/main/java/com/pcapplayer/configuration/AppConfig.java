package com.pcapplayer.configuration;

import com.pcapplayer.common.Secrets;

/** Typed view of application.yml (kebab-case keys). */
public record AppConfig(Server server, Storage storage, S3 s3, String workDir, Cache cache, Upload upload,
                        Replay replay, Extraction extraction, History history, HistogramCfg histogram,
                        ArchiveS3 archiveS3, AutoTag autoTag, Events events, Database database, Cluster cluster) {

    public record Server(String host, int port) {
    }

    public record Storage(String type, String filesystemRoot) {
    }

    public record S3(String endpoint, String region, String bucket, String accessKey, String secretKey,
                     boolean pathStyle, String prefix) {

        /** Never prints the secret key (records include every field in toString by default). */
        @Override
        public String toString() {
            return "S3[endpoint=" + endpoint + ", region=" + region + ", bucket=" + bucket + ", accessKey=" + accessKey
                    + ", secretKey=" + Secrets.mask(secretKey) + ", pathStyle=" + pathStyle + ", prefix=" + prefix + "]";
        }
    }

    public record Cache(long maxBytes) {
    }

    /**
     * Several pods (needs {@link Database}). Each pod registers with the address the others reach it at.
     *
     * @param podId            unique per pod; empty = the host name and port
     * @param advertiseAddress host the other pods call this one at; empty = env POD_IP, else this host's address
     */
    public record Cluster(String podId, String advertiseAddress) {
    }

    /**
     * The optional PostgreSQL catalog. With a URL, the catalog (records, categories, ICDs, events, history, ...) is kept
     * there instead of JSON objects in the blob store, and several pods can share it.
     *
     * @param url JDBC URL, e.g. {@code jdbc:postgresql://db:5432/pcapplayer}; empty = no database
     */
    public record Database(String url, String username, String password, int poolSize) {

        public boolean configured() {
            return url != null && !url.isBlank();
        }

        /** Never prints the password. */
        @Override
        public String toString() {
            return "Database[url=" + url + ", username=" + username + ", password=" + Secrets.mask(password) + ", poolSize=" + poolSize + "]";
        }
    }

    public record Upload(int expireMinutes) {
    }

    /**
     * @param maxActiveReplays     replays running at the same time, for all users together
     * @param groupConnectTimeoutMs how long records played together wait for their TCP clients to connect
     * @param tcpKeepTrying         TCP-server replays play even with no connection, retrying it in the background
     * @param tcpRetryIntervalMs    how often they retry
     */
    public record Replay(int connectTimeoutMs, int maxActiveReplays, long groupConnectTimeoutMs, boolean tcpKeepTrying,
                         long tcpRetryIntervalMs) {
    }

    public record Extraction(long fragmentTimeoutMs, long tcpGapTimeoutMs, long udpDuplicateWindowMs, long cacheMaxBytes) {
    }

    public record History(int size) {
    }

    public record HistogramCfg(int maxBins) {
    }

    /**
     * The organization's archive of recordings, a separate S3 from {@link S3}. Only read: the
     * application never writes to it or deletes from it. An empty bucket turns the archive sources off.
     *
     * @param rootPrefix the archive browser cannot go above this prefix
     * @param fileNameTimePattern how capture times are written in file names (e.g. {@code yyyy-MM-dd_HH-mm-ss}); empty =
     *                            files are timed by S3 LastModified
     * @param fileNameTimeZone    the time zone of those times (default Asia/Jerusalem)
     */
    public record ArchiveS3(String endpoint, String region, String bucket, String accessKey, String secretKey,
                            boolean pathStyle, String rootPrefix, String fileNameTimePattern, String fileNameTimeZone,
                            String serverFolderPrefix) {

        public boolean configured() {
            return bucket != null && !bucket.isBlank();
        }

        /** Never prints the secret key. */
        @Override
        public String toString() {
            return "ArchiveS3[endpoint=" + endpoint + ", region=" + region + ", bucket=" + bucket + ", accessKey=" + accessKey
                    + ", secretKey=" + Secrets.mask(secretKey) + ", pathStyle=" + pathStyle + ", rootPrefix=" + rootPrefix
                    + ", fileNameTimePattern=" + fileNameTimePattern + ", fileNameTimeZone=" + fileNameTimeZone
                    + ", serverFolderPrefix=" + serverFolderPrefix + "]";
        }
    }

    /**
     * @param maxFilesPerRun    a selection above this is refused before the run starts
     * @param workers           files processed in parallel within one job
     * @param maxConcurrentJobs jobs running at once; the others wait in a queue
     * @param floatTolerance    absolute tolerance for float equality in rules
     */
    /**
     * @param maxRecords           an event search checks at most this many overlapping records
     * @param archiveMarginMinutes archive files are pre-selected by S3 LastModified within the event range widened
     *                             by this much (a file is written when its capture ends)
     */
    public record Events(int maxRecords, int archiveMarginMinutes) {
    }

    public record AutoTag(int maxFilesPerRun, int workers, int maxConcurrentJobs, double floatTolerance) {
    }
}
