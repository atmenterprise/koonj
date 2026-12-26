package uk.appsthatmatter.koonj.server.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/** A rule that archives or recalls files on a schedule. */
@Entity
@Table(name = "automation_policies", indexes = {
        @Index(name = "idx_automation_policy_project", columnList = "project_id, name"),
        @Index(name = "idx_automation_policy_due", columnList = "enabled, next_run_at")})
@Getter
@Setter
public class AutomationPolicy {
    @Id @GeneratedValue
    private UUID id;
    @Column(nullable = false)
    private UUID projectId;
    @Column(nullable = false, length = 120)
    private String name;
    @Column(nullable = false)
    private boolean enabled;
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable = false, columnDefinition = "jsonb")
    private PolicyDefinition definition;
    /** A Spring cron expression, second first, read in {@link #zone}. */
    @Column(nullable = false, length = 120)
    private String cron;
    @Column(nullable = false, length = 64)
    private String zone;
    /** When the next run is due, or {@code null} while the policy is off. */
    private Instant nextRunAt;
    /** The account that created the policy, which receives its emails. */
    @Column(length = 255)
    private String ownerSubject;
    @Column(length = 320)
    private String ownerEmail;
    @Column(columnDefinition = "text")
    private String ownerName;
    @CreationTimestamp @Column(nullable = false)
    private Instant createdAt;
    @UpdateTimestamp @Column(nullable = false)
    private Instant updatedAt;
}
