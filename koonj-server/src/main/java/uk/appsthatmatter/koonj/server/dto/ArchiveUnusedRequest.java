package uk.appsthatmatter.koonj.server.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import uk.appsthatmatter.koonj.server.entity.ArchiveMode;
import uk.appsthatmatter.koonj.server.entity.FileCategory;
import uk.appsthatmatter.koonj.server.service.FileActivity;
import uk.appsthatmatter.koonj.server.service.SizeBand;

import java.util.UUID;

@Schema(description = "Archive the files of one source that match an Insights filter. The server selects the files.")
public record ArchiveUnusedRequest(@NotNull UUID sourceConnectionId, @NotNull UUID targetConnectionId,
        @Size(max = 4096) @Schema(description = "Only take files below this folder") String folder,
        FileCategory category, SizeBand sizeBand, @NotNull @Min(1) @Max(36500) Integer minAgeDays,
        @Min(1) @Max(36500) Integer maxAgeDays, @Schema(defaultValue = "ACTIVITY") FileActivity basis,
        @Schema(defaultValue = "STANDARD") String storageClass, @Schema(defaultValue = "COPY") ArchiveMode archiveMode) {
    public ArchiveUnusedRequest {
        if (basis == null) basis = FileActivity.ACTIVITY;
        if (archiveMode == null) archiveMode = ArchiveMode.COPY;
    }
}
