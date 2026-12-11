package uk.appsthatmatter.koonj.server.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import uk.appsthatmatter.koonj.server.entity.*;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * A registered storage connection. {@code providerType}, {@code region}, {@code objectPrefix} and
 * {@code pathStyleAccessEnabled} are kept for older clients and are derived from the connector, preset and options.
 */
@Schema(description = "Registered storage endpoint and authentication metadata")
public record ConnectionResponse(UUID id, String name, String connectorId, String preset, String presetName,
        String storageKind, ProviderType providerType,
        StorageRole role, String basePathOrBucket, String endpointUrl, Map<String, Object> options,
        StorageAuthMode authMode, String identityMode, String credentialKind, String secretRef, String awsRoleArn,
        String awsExternalId, String region, String objectPrefix, boolean pathStyleAccessEnabled, boolean active,
        Instant createdAt, Instant updatedAt) {

    /** {@code view} names the connector's preset and storage kind, or is {@code null} if it is not installed. */
    public static ConnectionResponse from(StorageConnection connection, ConnectorView view) {
        Map<String, Object> options = connection.getOptions() == null ? Map.of() : Map.copyOf(connection.getOptions());
        Object pathStyle = options.get("pathStyle");
        return new ConnectionResponse(connection.getId(), connection.getName(), connection.getConnectorId(),
                connection.getPreset(), ConnectorView.presetName(view, connection), ConnectorView.kind(view),
                connection.getProviderType(), connection.getRole(),
                connection.getBasePathOrBucket(), connection.getEndpointUrl(), options, connection.getAuthMode(),
                connection.getIdentityMode(), connection.getCredentialKind(), connection.getSecretRef(),
                connection.getAwsRoleArn(), connection.getAwsExternalId(), connection.option("region"),
                connection.option("prefix"), pathStyle == null || Boolean.parseBoolean(pathStyle.toString()),
                connection.isActive(), connection.getCreatedAt(), connection.getUpdatedAt());
    }
}
