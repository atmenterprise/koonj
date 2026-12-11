package uk.appsthatmatter.koonj.server.connectorruntime;

import uk.appsthatmatter.koonj.server.entity.ProviderType;

import java.util.Arrays;
import java.util.Optional;

/**
 * The connector and preset that replace each legacy {@link ProviderType}. Older API clients may still send a
 * provider type; responses keep reporting it for connections that have one.
 */
public final class LegacyProviders {
    public static final String LOCAL = "local";
    public static final String SMB = "smb";
    public static final String S3 = "s3";

    public record Mapping(ProviderType type, String connectorId, String preset) {}

    private static final Mapping[] MAPPINGS = {
            new Mapping(ProviderType.LOCAL, LOCAL, "local"),
            new Mapping(ProviderType.NAS, LOCAL, "nas"),
            new Mapping(ProviderType.SMB, SMB, "smb"),
            new Mapping(ProviderType.AWS_S3, S3, "aws"),
            new Mapping(ProviderType.MINIO, S3, "minio"),
            new Mapping(ProviderType.RUSTFS, S3, "rustfs"),
            new Mapping(ProviderType.SCALITY, S3, "scality"),
            new Mapping(ProviderType.CUSTOM_S3, S3, "custom"),
    };

    private LegacyProviders() {}

    public static Mapping of(ProviderType type) {
        return Arrays.stream(MAPPINGS).filter(mapping -> mapping.type() == type).findFirst().orElseThrow();
    }

    /** The legacy provider type for a connector and preset, when there is one. */
    public static Optional<ProviderType> type(String connectorId, String preset) {
        return Arrays.stream(MAPPINGS)
                .filter(mapping -> mapping.connectorId().equals(connectorId) && mapping.preset().equals(preset))
                .map(Mapping::type).findFirst();
    }
}
