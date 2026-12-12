package uk.appsthatmatter.koonj.server.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.util.UUID;

/** Whether a project may use an installed connector, and optionally the version it stays on. */
@Entity
@Table(name = "project_connectors", uniqueConstraints =
        @UniqueConstraint(name = "uk_project_connector", columnNames = {"project_id", "connector_id"}))
@Getter
@Setter
public class ProjectConnector {
    @Id
    private UUID id;

    @PrePersist
    void assignId() {
        if (id == null) id = UUID.randomUUID();
    }

    @Column(name = "project_id", nullable = false)
    private UUID projectId;
    @Column(name = "connector_id", nullable = false, length = 64)
    private String connectorId;
    private boolean enabled;
    @Column(length = 64)
    private String pinnedVersion;
    @UpdateTimestamp
    private Instant updatedAt;
}
