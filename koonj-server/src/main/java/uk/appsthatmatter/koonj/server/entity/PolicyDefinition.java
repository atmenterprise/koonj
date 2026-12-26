package uk.appsthatmatter.koonj.server.entity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import uk.appsthatmatter.koonj.server.service.FileActivity;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/** What a policy does. Each run keeps its own copy, so that an edit does not change a run in progress. */
@JsonIgnoreProperties(ignoreUnknown = true)
@Schema(description = "The files a policy selects and what it does with them")
public record PolicyDefinition(
        @NotNull @Schema(description = "ARCHIVE or RECALL") TransferJob.Operation operation,
        @NotNull @Schema(description = "The mounted source of an archive, or the archive a recall reads from") UUID sourceConnectionId,
        @NotNull @Schema(description = "The archive to write to, or the mounted destination of a recall") UUID targetConnectionId,
        @Size(max = 4096) @Schema(description = "Only files below this folder. Required for a recall") String folder,
        @Schema(description = "File types to include, or none for every type") Set<@NotNull FileCategory> categories,
        @Min(0) @Schema(description = "Smallest file size to include") Long minBytes,
        @Min(0) @Schema(description = "Largest file size to include") Long maxBytes,
        @Min(1) @Max(36500) @Schema(description = "Archive: unused for at least this many days (required). "
                + "Recall: archived at least this many days ago") Integer minAgeDays,
        @Min(1) @Max(36500) @Schema(description = "Recall only: archived at most this many days ago") Integer maxAgeDays,
        @Schema(description = "What an archive measures a file's age from", defaultValue = "ACTIVITY") FileActivity basis,
        @Schema(defaultValue = "COPY") ArchiveMode archiveMode,
        @Size(max = 64) String storageClass,
        @Schema(description = "Archive only: scan the source before selecting files", defaultValue = "true") Boolean scanFirst,
        @Min(1) @Schema(description = "Most files to transfer in one run") Long maxFiles,
        @Min(1) @Schema(description = "Most bytes to transfer in one run") Long maxTransferBytes,
        @Size(max = 50) List<@NotNull UUID> channelIds,
        Set<@NotNull PolicyEvent> notifyOn) {
    public PolicyDefinition {
        if (categories == null) categories = Set.of();
        if (basis == null) basis = FileActivity.ACTIVITY;
        if (archiveMode == null) archiveMode = ArchiveMode.COPY;
        if (scanFirst == null) scanFirst = true;
        channelIds = channelIds == null ? List.of() : channelIds.stream().distinct().toList();
        if (notifyOn == null) notifyOn = Set.of();
    }

    public boolean archives() { return operation == TransferJob.Operation.ARCHIVE; }

    public boolean purges() { return archives() && archiveMode == ArchiveMode.PURGE; }

    public boolean uses(UUID connectionId) {
        return connectionId.equals(sourceConnectionId) || connectionId.equals(targetConnectionId);
    }

    /** Drops the settings that do not apply to the operation. */
    public PolicyDefinition normalized(String cleanFolder, String cleanStorageClass) {
        return new PolicyDefinition(operation, sourceConnectionId, targetConnectionId, cleanFolder, categories, minBytes, maxBytes,
                minAgeDays, maxAgeDays, basis, archives() ? archiveMode : ArchiveMode.COPY, cleanStorageClass, archives() && scanFirst,
                maxFiles, maxTransferBytes, channelIds, notifyOn);
    }

    public PolicyDefinition withoutChannel(UUID channelId) {
        return new PolicyDefinition(operation, sourceConnectionId, targetConnectionId, folder, categories, minBytes, maxBytes,
                minAgeDays, maxAgeDays, basis, archiveMode, storageClass, scanFirst, maxFiles, maxTransferBytes,
                channelIds.stream().filter(id -> !id.equals(channelId)).toList(), notifyOn);
    }
}
