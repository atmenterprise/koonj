package uk.appsthatmatter.koonj.server.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import uk.appsthatmatter.koonj.server.entity.FileCategory;
import uk.appsthatmatter.koonj.server.service.TemperaturePolicyService.Temperature;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Aggregated views of the files that could be archived from a project's active sources. */
public final class InsightsResponse {
    private InsightsResponse() {}

    public record Totals(long fileCount, long sizeBytes) {
        public static final Totals NONE = new Totals(0, 0);

        public Totals plus(Totals other) {
            return new Totals(fileCount + other.fileCount, sizeBytes + other.sizeBytes);
        }
    }

    @Schema(description = "Stale files of one type. Categories never overlap, so their totals add up to the stale total.")
    public record QuickWin(FileCategory category,
            @Schema(description = "Up to three extensions, largest first") List<String> extensions,
            @Schema(description = "Number of distinct extensions in the group") int extensionCount, Totals totals) {}

    public record Summary(int staleDays,
            @Schema(description = "Every regular file on the active sources") Totals source,
            @Schema(description = "Files with no archive copy, last active at least staleDays ago") Totals stale,
            @Schema(description = "Files on the sources that already have an archive copy") Totals archivedCopies,
            @Schema(description = "Files without a modification time, which are never counted as stale") Totals undated,
            @Schema(description = "Files aged by their last access as well. Zero when no source reports access times.") long accessTimedFiles,
            @Schema(description = "Files that need another scan before their type is known") long unclassifiedFiles,
            List<QuickWin> quickWins) {}

    @Schema(description = "Files whose age in days is at least minDays and less than maxDays. The last bucket has no maxDays.")
    public record AgeBucket(int minDays, Integer maxDays, Temperature temperature) {}

    @Schema(description = "One row, with a cell for every age bucket in order")
    public record Row(String key, String label, List<Totals> cells) {}

    public enum AccessTimeStatus {
        /** Access times look usable. */
        RECORDED,
        /** The storage or its connector reports none, or the location has not been scanned since they were added. */
        NOT_REPORTED,
        /** No file was read recently, as happens on a mount that does not update access times. */
        NOT_UPDATED,
        /** Nearly every file was read at once, as a backup or virus scan does, which makes stale files look active. */
        BULK_READ
    }

    @Schema(description = "Whether a source's access times can be relied on to find stale files")
    public record AccessTimes(UUID connectionId, String name, AccessTimeStatus status,
            @Schema(description = "The day most files were read, for BULK_READ") LocalDate bulkReadOn) {}

    public record Heatmap(int staleDays, List<AgeBucket> buckets, List<Row> rows) {}
}
