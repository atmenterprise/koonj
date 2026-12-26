package uk.appsthatmatter.koonj.server.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import uk.appsthatmatter.koonj.server.entity.TransferWindow;

import java.util.List;

@Schema(description = "When bulk transfers on a connection are limited or blocked. No windows removes every limit.")
public record TransferLimitsRequest(
        @NotBlank @Size(max = 64) @Schema(example = "Europe/London") String zone,
        @NotNull @Size(max = 20) List<@NotNull @Valid TransferWindow> windows) {}
