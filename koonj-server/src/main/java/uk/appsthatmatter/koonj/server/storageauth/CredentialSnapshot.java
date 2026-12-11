package uk.appsthatmatter.koonj.server.storageauth;

import java.time.Instant;
import java.util.Map;

/**
 * One version of a connection's secret values: the fields of a connector credential kind, such as
 * {@code accessKeyId} and {@code secretAccessKey} for the {@code s3} connector's {@code access-keys}.
 */
record CredentialSnapshot(String version, String kind, Map<String, String> fields, Instant expiresAt) {
    CredentialSnapshot {
        fields = Map.copyOf(fields);
    }

    @Override public String toString() { return "Storage credential snapshot"; }
}
