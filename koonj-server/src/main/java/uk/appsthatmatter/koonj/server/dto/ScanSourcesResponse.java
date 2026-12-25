package uk.appsthatmatter.koonj.server.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record ScanSourcesResponse(List<JobResponse> jobs, int existingScanCount,
        @Schema(description = "Sources left out because their storage is unreachable or unexpectedly empty") int unavailableCount) {}
