package uk.appsthatmatter.koonj.server.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.UUID;

/**
 * The bytes of an installed bundle, keyed by {@link ConnectorInstallation#getId()}. PostgreSQL is the single source
 * of truth, so nodes need no shared volume: each verifies and caches the bundle when it first needs it.
 */
@Entity
@Table(name = "connector_bundles")
@Getter
@NoArgsConstructor
public class ConnectorBundleData {
    /** {@code BundleVerifier.MAX_BUNDLE_BYTES}. */
    public static final int MAX_BYTES = 256 * 1024 * 1024;

    @Id
    private UUID installationId;

    @Column(nullable = false, length = MAX_BYTES)
    private byte[] bytes;

    public ConnectorBundleData(UUID installationId, byte[] bytes) {
        this.installationId = installationId;
        this.bytes = bytes;
    }
}
