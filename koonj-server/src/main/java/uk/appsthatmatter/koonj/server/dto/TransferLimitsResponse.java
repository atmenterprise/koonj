package uk.appsthatmatter.koonj.server.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import uk.appsthatmatter.koonj.server.entity.TransferWindow;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Schema(description = "A connection's transfer windows and what they allow at the moment")
public record TransferLimitsResponse(UUID connectionId, String zone, List<TransferWindow> windows, Current current) {
    public record Current(boolean blocked, Integer maxFiles, Long maxBytesPerSecond,
                          @Schema(description = "When this changes, if it does") Instant until) {}
}
