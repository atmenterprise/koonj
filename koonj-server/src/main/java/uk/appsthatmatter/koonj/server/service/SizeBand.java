package uk.appsthatmatter.koonj.server.service;

/** File size ranges in decimal units, smallest first. The upper limit is exclusive. The query in
 * {@link StorageInsightsService} repeats these limits. */
public enum SizeBand {
    UNDER_1_MB(0, 1_000_000L, "Under 1 MB"),
    UNDER_100_MB(1_000_000L, 100_000_000L, "1–100 MB"),
    UNDER_1_GB(100_000_000L, 1_000_000_000L, "100 MB–1 GB"),
    UNDER_10_GB(1_000_000_000L, 10_000_000_000L, "1–10 GB"),
    OVER_10_GB(10_000_000_000L, Long.MAX_VALUE, "Over 10 GB");

    final long minBytes;
    final long maxBytes;
    final String label;

    SizeBand(long minBytes, long maxBytes, String label) {
        this.minBytes = minBytes;
        this.maxBytes = maxBytes;
        this.label = label;
    }
}
