package uk.appsthatmatter.koonj.server.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import uk.appsthatmatter.koonj.server.entity.PolicyDefinition;

@Schema(description = "A rule that archives or recalls files on a schedule")
public record PolicyRequest(@NotBlank @Size(max = 120) String name, boolean enabled, @NotNull @Valid PolicyDefinition definition,
        @NotBlank @Size(max = 120) @Schema(description = "Spring cron expression, second first", example = "0 0 2 * * *") String cron,
        @NotBlank @Size(max = 64) @Schema(description = "Time zone of the schedule", example = "Europe/London") String zone) {

    public record Enabled(@NotNull Boolean enabled) {}

    @Schema(description = "A rule to try without saving it")
    public record Preview(@NotNull @Valid PolicyDefinition definition, @NotBlank @Size(max = 120) String cron,
                          @NotBlank @Size(max = 64) String zone) {}
}
