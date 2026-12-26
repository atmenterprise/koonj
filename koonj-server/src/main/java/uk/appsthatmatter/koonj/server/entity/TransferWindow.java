package uk.appsthatmatter.koonj.server.entity;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.Set;

/** Hours of the week in which bulk transfers on a storage connection are slowed down or held. */
@Schema(description = "Weekly hours that limit or block bulk transfers")
public record TransferWindow(
        @NotEmpty @Schema(description = "The days on which the window starts") Set<@NotNull DayOfWeek> days,
        @NotNull @Schema(type = "string", example = "09:00") LocalTime start,
        @NotNull @Schema(type = "string", example = "18:00",
                description = "A time at or before the start is on the next day") LocalTime end,
        @NotNull Mode mode,
        @Min(1) @Max(64) @Schema(description = "LIMIT only: most files copied at once, across all workers") Integer maxFiles,
        @Min(TransferWindow.MIN_BYTES_PER_SECOND) @Schema(description = "LIMIT only: most bytes read and written per second, across all workers")
        Long maxBytesPerSecond) {
    /** Slower streams could reach the idle timeouts of storage services. */
    public static final long MIN_BYTES_PER_SECOND = 1_000_000;

    public enum Mode { LIMIT, BLOCK }
}
