package uk.appsthatmatter.koonj.server.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** When bulk transfers on a storage connection are limited or blocked. A connection without a row has no limits. */
@Entity
@Table(name = "connection_transfer_limits", indexes = @Index(name = "idx_transfer_limits_project", columnList = "project_id"))
@Getter
@Setter
public class TransferLimits {
    @Id
    private UUID connectionId;
    @Column(nullable = false)
    private UUID projectId;
    @Column(nullable = false, length = 64)
    private String zone;
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable = false, columnDefinition = "jsonb")
    private List<TransferWindow> windows;
    @UpdateTimestamp @Column(nullable = false)
    private Instant updatedAt;
}
