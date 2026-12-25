package uk.appsthatmatter.koonj.server.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** One run of a policy. It works through the matching files with one job at a time. */
@Entity
@Table(name = "policy_runs", indexes = {
        @Index(name = "idx_policy_run_project", columnList = "project_id, created_at"),
        @Index(name = "idx_policy_run_policy", columnList = "policy_id, created_at"),
        @Index(name = "idx_policy_run_state", columnList = "state")})
@Getter
@Setter
public class PolicyRun {
    public enum Trigger { SCHEDULE, MANUAL }

    public enum State {
        /** The source is being scanned. */
        SCANNING,
        /** The next job has not started yet, usually because another job is using the storage. */
        WAITING,
        RUNNING, COMPLETED, PARTIAL_FAILURE, FAILED, STOPPED, NO_MATCHES, SKIPPED;

        public static final List<State> ACTIVE = List.of(SCANNING, WAITING, RUNNING);

        public boolean active() { return ACTIVE.contains(this); }
    }

    @Id @GeneratedValue
    private UUID id;
    @Column(nullable = false)
    private UUID policyId;
    @Column(nullable = false)
    private UUID projectId;
    @Column(nullable = false, length = 120)
    private String policyName;
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable = false, columnDefinition = "jsonb")
    private PolicyDefinition definition;
    @Enumerated(EnumType.STRING) @Column(name = "run_trigger", nullable = false, length = 16)
    private Trigger trigger;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 16)
    private State state;
    /** When a scheduled run was due. */
    private Instant scheduledFor;
    /** Who started a manual run. */
    @Column(columnDefinition = "text")
    private String triggeredBy;
    @Column(length = 255)
    private String ownerSubject;
    @Column(length = 320)
    private String ownerEmail;
    /** The job whose result has not been counted yet. */
    private UUID currentJobId;
    @Column(nullable = false)
    private boolean scanned;
    @Column(nullable = false)
    private boolean stopRequested;
    /** Since when the next job could not be started. */
    private Instant waitingSince;
    /** The last file that was selected. Batches continue after it, so a run tries each file at most once. */
    private Long cursorBytes;
    private UUID cursorId;
    private Long matchedFiles;
    private Long matchedBytes;
    @Column(nullable = false)
    private int batches;
    @Column(nullable = false)
    private long succeededFiles;
    @Column(nullable = false)
    private long failedFiles;
    @Column(nullable = false)
    private long skippedFiles;
    @Column(nullable = false)
    private long transferredBytes;
    @Column(columnDefinition = "text")
    private String reason;
    @Column(nullable = false)
    private Instant createdAt;
    private Instant completedAt;
}
