package uk.appsthatmatter.koonj.server.entity;

import uk.appsthatmatter.koonj.server.security.ProjectScope;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@DynamicUpdate
@Table(name = "transfer_jobs", indexes = {@Index(columnList = "created_at"), @Index(columnList = "status"),
        @Index(name = "idx_transfer_job_dispatch", columnList = "status, dispatch_after"),
        @Index(name = "idx_transfer_job_attempt", columnList = "worker_attempt"),
        @Index(name = "idx_transfer_job_worker_instance", columnList = "worker_instance"),
        @Index(name = "idx_transfer_job_interactive", columnList = "project_id, interactive_file_id, created_at"),
        @Index(name = "idx_transfer_job_policy_run", columnList = "policy_run_id"),
        @Index(name = "idx_transfer_job_project_created", columnList = "project_id, created_at"),
        @Index(name = "idx_transfer_job_project_owner_created", columnList = "project_id, owner_subject, created_at")})
@Getter
@Setter
public class TransferJob {
    public enum Operation { ARCHIVE, RECALL, SCAN }
    public enum Status { PENDING, RUNNING, PAUSING, PAUSED, STOPPING, STOPPED, COMPLETED, PARTIAL_FAILURE, FAILED }

    @Id @GeneratedValue
    private UUID id;

    @Column(nullable = false)
    @ColumnDefault("'" + ProjectScope.LEGACY_VALUE + "'")
    private UUID projectId = ProjectScope.LEGACY;

    @Enumerated(EnumType.STRING) @Column(nullable = false)
    private Operation operation;
    @Enumerated(EnumType.STRING) @Column(nullable = false)
    private Status status = Status.PENDING;
    @Column(nullable = false)
    private UUID sourceConnectionId;
    private UUID targetConnectionId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    @ColumnDefault("'COPY'")
    private ArchiveMode archiveMode = ArchiveMode.COPY;
    @Column(nullable = false)
    @ColumnDefault("false")
    private boolean deleteFromTarget;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private List<String> requestedPaths = new ArrayList<>();
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private TransferPlan plan;
    private UUID interactiveFileId;
    private Instant recallReadyAt;
    /** Set while the job waits for a connection that blocks transfers. Its status is PENDING. */
    private Instant heldUntil;
    private UUID dispatchGeneration;
    private Instant dispatchAfter;
    private String dispatchPool;
    private UUID workerAttempt;
    private UUID workerInstance;
    private Instant workerHeartbeat;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private List<String> activePaths;
    /** Started by Koonj to bring a catalog up to date, or by a policy. Everyone in the project can see and control it. */
    @Column(nullable = false)
    @ColumnDefault("false")
    private boolean automatic;
    /** A scan may clear the catalog when the storage lists nothing. */
    @Column(nullable = false)
    @ColumnDefault("false")
    private boolean acceptEmpty;
    /** The policy run that started this job. */
    private UUID policyRunId;
    private UUID restartedFrom;
    private UUID restartedAs;
    @Column(nullable = false)
    @ColumnDefault("5")
    private int priority = 5;
    private int totalFiles;
    private int processedFiles;
    private int failedFiles;
    @Column(nullable = false)
    @ColumnDefault("0")
    private int skippedFiles;
    @Transient
    private Integer scannedFileCount;
    private long totalBytes;
    private long transferredBytes;
    @Column(columnDefinition = "text")
    private String triggeredBy;
    @Column(columnDefinition = "text")
    private String triggeredByName;
    @Column(length = 255)
    private String ownerSubject;
    @Column(length = 320)
    private String ownerEmail;
    @CreationTimestamp
    private Instant createdAt;
    private Instant startedAt;
    private Instant completedAt;
    @Column(columnDefinition = "text")
    private String details;
}
