package uk.appsthatmatter.koonj.server.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import uk.appsthatmatter.koonj.notification.NotificationChannel;
import uk.appsthatmatter.koonj.server.dto.InsightsResponse.AccessTimes;
import uk.appsthatmatter.koonj.server.dto.InsightsResponse.Totals;
import uk.appsthatmatter.koonj.server.entity.AutomationPolicy;
import uk.appsthatmatter.koonj.server.entity.PolicyDefinition;
import uk.appsthatmatter.koonj.server.entity.PolicyRun;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Schema(description = "A policy with its next and latest run")
public record PolicyResponse(UUID id, String name, boolean enabled, PolicyDefinition definition, String cron, String zone,
        Instant nextRunAt, @Schema(description = "Who created the policy and receives its emails") String owner,
        Instant createdAt, Instant updatedAt, Run lastRun) {
    public static PolicyResponse from(AutomationPolicy policy, PolicyRun lastRun) {
        return new PolicyResponse(policy.getId(), policy.getName(), policy.isEnabled(), policy.getDefinition(), policy.getCron(),
                policy.getZone(), policy.getNextRunAt(), policy.getOwnerName(), policy.getCreatedAt(), policy.getUpdatedAt(),
                lastRun == null ? null : Run.from(lastRun));
    }

    @Schema(description = "One run of a policy, with the totals of its finished jobs")
    public record Run(UUID id, UUID policyId, String policyName, PolicyDefinition definition, PolicyRun.Trigger trigger, PolicyRun.State state,
            Instant scheduledFor, String triggeredBy, UUID currentJobId, Long matchedFiles, Long matchedBytes, int batches,
            long succeededFiles, long failedFiles, long skippedFiles, long transferredBytes, String reason,
            Instant createdAt, Instant completedAt) {
        public static Run from(PolicyRun run) {
            return new Run(run.getId(), run.getPolicyId(), run.getPolicyName(), run.getDefinition(), run.getTrigger(), run.getState(),
                    run.getScheduledFor(), run.getTriggeredBy(), run.getCurrentJobId(), run.getMatchedFiles(), run.getMatchedBytes(),
                    run.getBatches(), run.getSucceededFiles(), run.getFailedFiles(), run.getSkippedFiles(), run.getTransferredBytes(),
                    run.getReason(), run.getCreatedAt(), run.getCompletedAt());
        }
    }

    public record RunDetails(Run run, @Schema(description = "The latest jobs of the run, newest first") List<JobResponse> jobs) {}

    public record Sample(String path, long sizeBytes) {}

    @Schema(description = "What a policy would do now, from the catalog as it is. Nothing is transferred.")
    public record Preview(Totals matching,
            @Schema(description = "The most that one run can transfer within its limits") Totals mostPerRun,
            @Schema(description = "What the first job would take") Totals firstBatch,
            @Schema(description = "Files left out because their archive path belongs to another source") Totals blocked,
            @Schema(description = "The largest files of the first job") List<Sample> samples, List<Instant> nextRuns,
            @Schema(description = "When the mounted storage was last scanned") Instant lastScannedAt,
            @Schema(description = "Whether the source's access times can be relied on, when the rule uses them") AccessTimes accessTimes) {}

    @Schema(description = "A notification channel that a policy can use. Its settings are only visible to administrators.")
    public record Channel(UUID id, String name, NotificationChannel.Type type, boolean enabled) {}
}
