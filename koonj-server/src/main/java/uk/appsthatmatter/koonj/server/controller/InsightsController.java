package uk.appsthatmatter.koonj.server.controller;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.parameters.P;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import uk.appsthatmatter.koonj.server.dto.ArchiveUnusedRequest;
import uk.appsthatmatter.koonj.server.dto.FileResponse;
import uk.appsthatmatter.koonj.server.dto.InsightsResponse;
import uk.appsthatmatter.koonj.server.dto.JobResponse;
import uk.appsthatmatter.koonj.server.dto.PageResponse;
import uk.appsthatmatter.koonj.server.entity.FileCategory;
import uk.appsthatmatter.koonj.server.security.PermissionRules;
import uk.appsthatmatter.koonj.server.service.FileActivity;
import uk.appsthatmatter.koonj.server.service.SizeBand;
import uk.appsthatmatter.koonj.server.service.StorageInsightsService;
import uk.appsthatmatter.koonj.server.service.StorageInsightsService.Dimension;
import uk.appsthatmatter.koonj.server.service.StorageInsightsService.FileFilter;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/insights")
@PreAuthorize(PermissionRules.CATALOG_VIEW)
public class InsightsController {
    private static final String STALE_DAYS = "180";
    private final StorageInsightsService insights;

    public InsightsController(StorageInsightsService insights) { this.insights = insights; }

    @GetMapping("/summary")
    @Operation(summary = "Summarize stale data", description = "Total the files on active sources that were last active at least "
            + "staleDays ago and have no archive copy, grouped by file type.")
    public InsightsResponse.Summary summary(@RequestParam(required = false) UUID connectionId,
            @RequestParam(required = false) @Size(max = 4096) String folder,
            @RequestParam(defaultValue = STALE_DAYS) @Min(1) @Max(36500) int staleDays,
            @RequestParam(defaultValue = "ACTIVITY") FileActivity basis) {
        return insights.summary(connectionId, folder, staleDays, basis);
    }

    @GetMapping("/heatmap")
    @Operation(summary = "Read the data age heatmap", description = "Total archivable files by age and by type, size or location. "
            + "Age buckets include the project's temperature thresholds.")
    public InsightsResponse.Heatmap heatmap(@RequestParam(required = false) UUID connectionId,
            @RequestParam(required = false) @Size(max = 4096) String folder,
            @RequestParam(defaultValue = STALE_DAYS) @Min(1) @Max(36500) int staleDays,
            @RequestParam(defaultValue = "ACTIVITY") FileActivity basis,
            @RequestParam(defaultValue = "TYPE") Dimension rows) {
        return insights.heatmap(connectionId, folder, staleDays, basis, rows);
    }

    @GetMapping("/folders")
    @Operation(summary = "Find the folders that hold stale data", description = "List the folders directly below a folder of one source, "
            + "with everything inside them, or list the sources when no connection is given.")
    public InsightsResponse.Folders folders(@RequestParam(required = false) UUID connectionId,
            @RequestParam(required = false) @Size(max = 4096) String folder,
            @RequestParam(defaultValue = STALE_DAYS) @Min(1) @Max(36500) int staleDays,
            @RequestParam(defaultValue = "ACTIVITY") FileActivity basis) {
        return insights.folders(connectionId, folder, staleDays, basis);
    }

    @GetMapping("/trend")
    @Operation(summary = "Read the stale data trend", description = "Daily totals for the last days. They are recorded for staleDays of "
            + "90, 180 and 365 only.")
    public List<InsightsResponse.TrendPoint> trend(@RequestParam(required = false) UUID connectionId,
            @RequestParam(defaultValue = STALE_DAYS) @Min(1) @Max(36500) int staleDays,
            @RequestParam(defaultValue = "ACTIVITY") FileActivity basis,
            @RequestParam(defaultValue = "365") @Min(1) @Max(3650) int days) {
        return insights.trend(connectionId, staleDays, basis, days);
    }

    @GetMapping("/access-times")
    @Operation(summary = "Check source access times", description = "Report sources whose access times are missing, look frozen, "
            + "or were updated in bulk within staleDays by a tool such as a backup.")
    public List<InsightsResponse.AccessTimes> accessTimes(@RequestParam(defaultValue = STALE_DAYS) @Min(1) @Max(36500) int staleDays) {
        return insights.accessTimes(staleDays);
    }

    @GetMapping("/archive-preview")
    @Operation(summary = "Preview an archive of unused files", description = "Total, per source, the files that match and the ones "
            + "the next archive job would take. Give the destination to leave out paths it already holds for another source.")
    public List<InsightsResponse.ArchivePreview> archivePreview(@RequestParam(required = false) UUID connectionId,
            @RequestParam(required = false) @Size(max = 4096) String folder,
            @RequestParam(required = false) UUID targetConnectionId,
            @RequestParam(required = false) FileCategory category, @RequestParam(required = false) SizeBand sizeBand,
            @RequestParam @Min(1) @Max(36500) int minAgeDays,
            @RequestParam(required = false) @Min(1) @Max(36500) Integer maxAgeDays,
            @RequestParam(defaultValue = "ACTIVITY") FileActivity basis) {
        return insights.archivePreview(new FileFilter(connectionId, folder, category, sizeBand, minAgeDays, maxAgeDays, basis), targetConnectionId);
    }

    @PostMapping("/archive")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @PreAuthorize(PermissionRules.ARCHIVE_UNUSED)
    @Operation(summary = "Archive unused files", description = "Queue an archive of one source's files that match, largest first, up to "
            + "the job limit. Files used since the last scan are skipped.")
    public JobResponse archive(@P("request") @Valid @RequestBody ArchiveUnusedRequest request) {
        return insights.archive(request);
    }

    @GetMapping("/files")
    @Operation(summary = "List archivable files", description = "Browse the files behind a heatmap cell or quick win, largest first.")
    public PageResponse<FileResponse> files(@RequestParam(required = false) UUID connectionId,
            @RequestParam(required = false) @Size(max = 4096) String folder,
            @RequestParam(required = false) FileCategory category, @RequestParam(required = false) SizeBand sizeBand,
            @RequestParam(required = false) @Min(0) @Max(36500) Integer minAgeDays,
            @RequestParam(required = false) @Min(1) @Max(36500) Integer maxAgeDays,
            @RequestParam(defaultValue = "ACTIVITY") FileActivity basis,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "25") @Min(1) @Max(200) int size) {
        return insights.files(new FileFilter(connectionId, folder, category, sizeBand, minAgeDays, maxAgeDays, basis), page, size);
    }

    @GetMapping(value = "/files/export", produces = "text/csv;charset=UTF-8")
    @Operation(summary = "Export archivable files", description = "Download every file that matches as CSV, largest first.")
    public ResponseEntity<StreamingResponseBody> export(@RequestParam(required = false) UUID connectionId,
            @RequestParam(required = false) @Size(max = 4096) String folder,
            @RequestParam(required = false) FileCategory category, @RequestParam(required = false) SizeBand sizeBand,
            @RequestParam(required = false) @Min(0) @Max(36500) Integer minAgeDays,
            @RequestParam(required = false) @Min(1) @Max(36500) Integer maxAgeDays,
            @RequestParam(defaultValue = "ACTIVITY") FileActivity basis) {
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"koonj-stale-files.csv\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(insights.export(new FileFilter(connectionId, folder, category, sizeBand, minAgeDays, maxAgeDays, basis)));
    }
}
