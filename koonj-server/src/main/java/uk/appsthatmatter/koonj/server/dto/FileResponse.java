package uk.appsthatmatter.koonj.server.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import uk.appsthatmatter.koonj.server.entity.Compression;
import uk.appsthatmatter.koonj.server.entity.EntryType;
import uk.appsthatmatter.koonj.server.entity.FileMetadata;
import uk.appsthatmatter.koonj.server.entity.StorageState;

import java.time.Instant;
import java.util.UUID;

@Schema(description = "Catalog entry with source path, checksum, lifecycle state and any associated S3 object")
public record FileResponse(UUID id, UUID connectionId, UUID sourceConnectionId, UUID targetConnectionId, String relativePath,
        String fileName, EntryType entryType, String symlinkTarget, long sizeBytes, String checksumSha256,
        StorageState storageState, String s3Key, String s3StorageClass, Instant lastModifiedAt,
        @Schema(description = "When the file was last read, if the storage reports it. Excludes reads by Koonj.") Instant lastAccessedAt,
        Instant archivedAt, String errorMessage,
        @Schema(description = "Set on packed files, links to them, and originals archived inside one, whose s3Key is the packed file")
        Compression compression, Long originalSizeBytes, Integer entryCount) {
    public static FileResponse from(FileMetadata file) {
        UUID connectionId = file.getConnection().getId();
        return new FileResponse(file.getId(), connectionId, connectionId,
                file.getTargetConnection() == null ? null : file.getTargetConnection().getId(), file.getRelativePath(),
                file.getFileName(), file.getEntryType(), file.getSymlinkTarget(), file.getSizeBytes(), file.getChecksumSha256(),
                file.getStorageState(), file.getS3Key(), file.getS3StorageClass(), file.getLastModifiedAt(),
                file.getLastAccessedAt(), file.getArchivedAt(), file.getErrorMessage(),
                file.getCompression(), file.getOriginalSizeBytes(), file.getEntryCount());
    }
}
