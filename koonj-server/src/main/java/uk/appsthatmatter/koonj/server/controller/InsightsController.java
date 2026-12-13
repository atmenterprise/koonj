package uk.appsthatmatter.koonj.server.controller;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uk.appsthatmatter.koonj.server.dto.FileResponse;
import uk.appsthatmatter.koonj.server.dto.InsightsResponse;
import uk.appsthatmatter.koonj.server.dto.PageResponse;
import uk.appsthatmatter.koonj.server.entity.FileCategory;
import uk.appsthatmatter.koonj.server.security.PermissionRules;
import uk.appsthatmatter.koonj.server.service.SizeBand;
import uk.appsthatmatter.koonj.server.service.StorageInsightsService;
import uk.appsthatmatter.koonj.server.service.StorageInsightsService.Dimension;
import uk.appsthatmatter.koonj.server.service.StorageInsightsService.FileFilter;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/insights")
@PreAuthorize(PermissionRules.CATALOG_VIEW)
public class InsightsController {
    private static final String STALE_DAYS = "180";
    private final StorageInsightsService insights;

    public InsightsController(StorageInsightsService insights) { this.insights = insights; }

    @GetMapping("/summary")
    @Operation(summary = "Summarize stale data", description = "Total the files on active sources that were last modified at least "
            + "staleDays ago and have no archive copy, grouped by file type.")
    public InsightsResponse.Summary summary(@RequestParam(required = false) UUID connectionId,
            @RequestParam(defaultValue = STALE_DAYS) @Min(1) @Max(36500) int staleDays) {
        return insights.summary(connectionId, staleDays);
    }

    @GetMapping("/heatmap")
    @Operation(summary = "Read the data age heatmap", description = "Total archivable files by age and by type, size or location. "
            + "Age buckets include the project's temperature thresholds.")
    public InsightsResponse.Heatmap heatmap(@RequestParam(required = false) UUID connectionId,
            @RequestParam(defaultValue = STALE_DAYS) @Min(1) @Max(36500) int staleDays,
            @RequestParam(defaultValue = "TYPE") Dimension rows) {
        return insights.heatmap(connectionId, staleDays, rows);
    }

    @GetMapping("/files")
    @Operation(summary = "List archivable files", description = "Browse the files behind a heatmap cell or quick win, largest first.")
    public PageResponse<FileResponse> files(@RequestParam(required = false) UUID connectionId,
            @RequestParam(required = false) FileCategory category, @RequestParam(required = false) SizeBand sizeBand,
            @RequestParam(required = false) @Min(0) @Max(36500) Integer minAgeDays,
            @RequestParam(required = false) @Min(1) @Max(36500) Integer maxAgeDays,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "25") @Min(1) @Max(200) int size) {
        return insights.files(new FileFilter(connectionId, category, sizeBand, minAgeDays, maxAgeDays), page, size);
    }
}
