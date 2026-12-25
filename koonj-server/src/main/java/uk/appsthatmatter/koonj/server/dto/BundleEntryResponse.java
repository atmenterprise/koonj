package uk.appsthatmatter.koonj.server.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import uk.appsthatmatter.koonj.server.entity.FileMovement;

@Schema(description = "One file inside a compressed archive, by the path it had when it was archived")
public record BundleEntryResponse(String path, long sizeBytes, String checksumSha256) {
    public static BundleEntryResponse from(FileMovement movement) {
        return new BundleEntryResponse(movement.getSourcePath(), movement.getSizeBytes(), movement.getSourceChecksum());
    }
}
