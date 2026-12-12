package uk.appsthatmatter.koonj.server.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import uk.appsthatmatter.koonj.server.entity.ProviderType;
import uk.appsthatmatter.koonj.server.entity.StorageAuthMode;
import uk.appsthatmatter.koonj.server.entity.StorageRole;

import java.util.Map;

/**
 * A storage connection served by an installed connector. Older clients may send {@code providerType} with the S3
 * fields {@code region}, {@code objectPrefix} and {@code pathStyleAccessEnabled} instead of {@code connectorId},
 * {@code preset} and {@code options}; the server maps them.
 */
@Schema(description = "Storage endpoint and its authentication settings")
public record ConnectionRequest(
        @NotBlank @Size(max = 255) @Schema(example = "MinIO Cold Vault") String name,
        @Size(max = 64) @Pattern(regexp = "[a-z0-9][a-z0-9-]*") @Schema(example = "s3",
                description = "An installed connector enabled for this project") String connectorId,
        @Size(max = 64) @Pattern(regexp = "[a-z0-9][a-z0-9-]*") @Schema(example = "minio") String preset,
        @Schema(description = "Legacy alternative to connectorId and preset") ProviderType providerType,
        @NotNull StorageRole role,
        @NotBlank @Size(max = 4096) @Schema(description = "Absolute mounted root, share, bucket or container") String basePathOrBucket,
        @Schema(description = "Service URL, when the connector needs one", example = "https://minio.example.com")
        @Size(max = 2048) String endpointUrl,
        @Schema(description = "Connector options, validated against the connector's schema") Map<String, Object> options,
        StorageAuthMode authMode,
        @Size(max = 64) @Schema(description = "Connector identity mode, for CONNECTOR_IDENTITY", example = "gcp-adc")
        String identityMode,
        @Size(max = 100) String secretRef,
        @Valid @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) @Schema(accessMode = Schema.AccessMode.WRITE_ONLY)
        StorageCredentialInput credentials,
        @Size(max = 255) String awsRoleArn,
        @Size(max = 255) @Schema(description = "Legacy S3 region; use options.region") String region,
        @Size(max = 255) @Schema(description = "Legacy S3 prefix; use options.prefix") String objectPrefix,
        @Schema(description = "Legacy S3 path-style flag; use options.pathStyle") Boolean pathStyleAccessEnabled,
        @Schema(defaultValue = "true") Boolean active) {

    @JsonAnySetter
    public void rejectUnsupportedField(String field, Object ignored) {
        throw new IllegalArgumentException("Unsupported storage connection field");
    }
}
