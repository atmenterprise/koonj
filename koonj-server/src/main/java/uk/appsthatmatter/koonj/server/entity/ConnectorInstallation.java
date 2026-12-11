package uk.appsthatmatter.koonj.server.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/**
 * A connector version installed on this Koonj instance. Instance-wide, not project-scoped: connector code runs in
 * the JVM, so it is loaded once for every project. This is a deliberate exception to project isolation, and only
 * administrators with {@code CONNECTOR_INSTALL} write to it. Projects choose what they use through
 * {@link ProjectConnector}. The bundle bytes live in {@link ConnectorBundleData}, so listings never load them.
 */
@Entity
@Table(name = "connector_installations", uniqueConstraints =
        @UniqueConstraint(name = "uk_connector_installation_version", columnNames = {"connector_id", "version"}))
@Getter
@Setter
public class ConnectorInstallation {
    public enum Status { INSTALLED, REMOVED }

    /** Where the bundle came from. Bootstrap bundles ship inside Koonj and migrate existing deployments. */
    public enum Source { CATALOG, UPLOAD, BOOTSTRAP }

    @Id
    private UUID id;

    @PrePersist
    void assignId() {
        if (id == null) id = UUID.randomUUID();
    }

    @Column(name = "connector_id", nullable = false, length = 64)
    private String connectorId;
    @Column(nullable = false, length = 64)
    private String version;
    @Column(nullable = false, length = 16)
    private String apiVersion;
    @Column(nullable = false)
    private String displayName;
    @Column(nullable = false, length = 64)
    private String sha256;
    private long sizeBytes;
    @Column(length = 16)
    private String signerKeyId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.INSTALLED;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Source source;
    @Column(nullable = false, columnDefinition = "text")
    private String descriptorJson;
    @Column(nullable = false)
    private String installedBy;
    @Column(nullable = false)
    private Instant installedAt;
}
