package uk.appsthatmatter.koonj.server.storageauth;

import uk.appsthatmatter.koonj.server.entity.ProviderType;
import uk.appsthatmatter.koonj.server.entity.StorageConnection;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;

/**
 * What an encrypted credential is bound to. Changing any of it, such as the bucket, host or options, makes the
 * stored credential undecryptable, so new credentials must be entered.
 *
 * <p>Version 2 envelopes bind the connector, preset, location, endpoint, a digest of the options and the credential
 * kind. Version 1 envelopes, written before connectors were installable, bind the legacy provider type and S3
 * settings, which are read from the {@code s3} options.
 */
public record CredentialTarget(UUID project, UUID connection, String connectorId, String preset, String location,
                               String endpoint, String optionsDigest, String credentialKind,
                               ProviderType legacyProvider, String region, String prefix, boolean pathStyle) {
    public static CredentialTarget from(StorageConnection settings) {
        Map<String, Object> options = settings.getOptions() == null ? Map.of() : settings.getOptions();
        Object pathStyle = options.get("pathStyle");
        return new CredentialTarget(settings.getProjectId(), settings.getId(), settings.getConnectorId(),
                settings.getPreset(), settings.getBasePathOrBucket(), settings.getEndpointUrl(), digest(options),
                settings.getCredentialKind(), settings.getProviderType(),
                Objects.requireNonNullElse(settings.option("region"), "us-east-1"), settings.option("prefix"),
                pathStyle == null || Boolean.parseBoolean(pathStyle.toString()));
    }

    /** SHA-256 of the options in key order. */
    static String digest(Map<String, Object> options) {
        var canonical = new StringBuilder();
        new TreeMap<>(options).forEach((key, value) -> {
            if (value != null) canonical.append(key).append('\u0000').append(value).append('\u0000');
        });
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
