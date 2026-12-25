package uk.appsthatmatter.koonj.server.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

@Schema(description = "An accepted connection check. Results are current once their checkedAt is not before checkedAfter.")
public record ConnectionCheckResponse(Instant checkedAfter) {}
