package uk.appsthatmatter.koonj.server.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

import java.time.LocalDate;
import java.util.UUID;

/** How much of a source was stale on one day, for one stale period and one way of measuring age. */
@Entity
@Table(name = "stale_snapshots",
        uniqueConstraints = @UniqueConstraint(columnNames = {"connection_id", "recorded_on", "stale_days", "modified_only"}))
@Getter
@Setter
public class StaleSnapshot {
    @Id @GeneratedValue
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private StorageConnection connection;
    /** The UTC day. */
    @Column(nullable = false)
    private LocalDate recordedOn;
    private int staleDays;
    /** Whether reads were ignored when measuring age. */
    private boolean modifiedOnly;
    private long sourceFiles;
    private long sourceBytes;
    private long staleFiles;
    private long staleBytes;
}
