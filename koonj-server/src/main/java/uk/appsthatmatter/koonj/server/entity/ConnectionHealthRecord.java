package uk.appsthatmatter.koonj.server.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

import java.time.Instant;
import java.util.UUID;

/** The last connectivity check of a connection. Kept apart from the connection so checks do not count as edits. */
@Entity
@Table(name = "connection_health")
@Getter
@Setter
public class ConnectionHealthRecord {
    @Id
    private UUID connectionId;
    @MapsId
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "connection_id")
    @OnDelete(action = OnDeleteAction.CASCADE)
    private StorageConnection connection;
    private boolean healthy;
    @Column(columnDefinition = "text")
    private String message;
    /** {@code null} when a scan recorded a result before any check ran. */
    private Instant checkedAt;
    private Instant offlineSince;
    /** When the storage, or its content, last came back. */
    private Instant recoveredAt;
    /** Set while the storage lists nothing although the catalog has entries for it. */
    private Instant emptySince;
}
