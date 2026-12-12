package uk.appsthatmatter.koonj.server.entity;

import uk.appsthatmatter.koonj.server.security.ProjectScope;
import com.fasterxml.jackson.annotation.JsonIgnore;
import org.hibernate.annotations.Check;
import org.hibernate.annotations.ColumnDefault;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "storage_connections", uniqueConstraints =
        @UniqueConstraint(name = "uk_storage_project_name", columnNames = {"project_id", "name"}))
@Check(name = "storage_connections_credential_envelope_check",
        constraints = "(auth_mode = 'ENCRYPTED_CREDENTIALS') = (credential_envelope is not null)")
@Getter
@Setter
public class StorageConnection {
    @Id
    private UUID id;

    @PrePersist
    void assignId() {
        if (id == null) id = UUID.randomUUID();
    }

    @Column(nullable = false)
    @ColumnDefault("'" + ProjectScope.LEGACY_VALUE + "'")
    private UUID projectId = ProjectScope.LEGACY;

    @Column(nullable = false)
    private String name;
    /** The installed connector that serves this connection, such as {@code local}, {@code s3} or {@code gcs}. */
    @Column(length = 64)
    private String connectorId;
    /** One of the connector's presets, such as {@code minio} for {@code s3}, or {@code null}. */
    @Column(length = 64)
    private String preset;
    /** Non-secret connector options, validated against the connector's schema. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private Map<String, Object> options = new LinkedHashMap<>();
    /** The connector identity mode, such as {@code gcp-adc}, when {@link #authMode} is {@code CONNECTOR_IDENTITY}. */
    @Column(length = 64)
    private String identityMode;
    /**
     * Legacy provider column, kept readable for migration and for version 1 credential envelopes, which bind its
     * name. New connections that map onto a legacy provider still record it.
     */
    @Enumerated(EnumType.STRING)
    private ProviderType providerType;
    @Enumerated(EnumType.STRING) @Column(nullable = false)
    private StorageRole role;
    @Column(nullable = false, columnDefinition = "text")
    private String basePathOrBucket;
    @Column(columnDefinition = "text")
    private String endpointUrl;
    /** Legacy S3 column; the {@code region} option replaces it. */
    private String region;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private StorageAuthMode authMode;
    private String secretRef;
    /** The connector credential kind held by {@link #credentialEnvelope}, such as {@code access-keys}. */
    @Column(length = 64)
    private String credentialKind;
    @JsonIgnore
    @Column(length = 16384)
    private byte[] credentialEnvelope;
    private String awsRoleArn;
    private String awsExternalId;
    /** Legacy S3 column; the {@code prefix} option replaces it. */
    private String objectPrefix;
    /** Legacy S3 column; the {@code pathStyle} option replaces it. */
    private boolean pathStyleAccessEnabled = true;
    private boolean active = true;
    @CreationTimestamp
    private Instant createdAt;
    @UpdateTimestamp
    private Instant updatedAt;

    /** A string option, or {@code null}. */
    public String option(String name) {
        Object value = options == null ? null : options.get(name);
        return value == null ? null : value.toString();
    }
}
