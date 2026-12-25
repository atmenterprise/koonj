package uk.appsthatmatter.koonj.server.notification;

import uk.appsthatmatter.koonj.notification.NotificationEvent;
import uk.appsthatmatter.koonj.server.entity.PolicyEvent;
import uk.appsthatmatter.koonj.server.entity.PolicyRun;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;

/** The summary a policy sends to its channels. */
public final class PolicyNotification {
    private PolicyNotification() {}

    public static NotificationEvent of(PolicyRun run, PolicyEvent event, String project, Instant nextRun) {
        var details = new LinkedHashMap<String, Object>();
        details.put("policy", run.getPolicyName());
        if (project != null) details.put("project", project);
        details.put("operation", run.getDefinition().purges() ? "PURGE" : run.getDefinition().operation().name());
        details.put("result", event == PolicyEvent.STARTED ? "STARTED" : run.getState().name());
        details.put("trigger", run.getTrigger().name());
        if (run.getScheduledFor() != null) details.put("scheduledFor", run.getScheduledFor().toString());
        if (event != PolicyEvent.STARTED && run.getState() != PolicyRun.State.SKIPPED) {
            details.put("succeeded", run.getSucceededFiles());
            details.put("failed", run.getFailedFiles());
            details.put("skipped", run.getSkippedFiles());
            details.put("bytesMoved", run.getTransferredBytes());
            details.put("durationSeconds", Duration.between(run.getCreatedAt(), run.getCompletedAt()).toSeconds());
        }
        if (run.getReason() != null) details.put("reason", run.getReason());
        if (nextRun != null) details.put("nextRun", nextRun.toString());
        details.put("policyId", run.getPolicyId().toString());
        if (run.getId() != null) details.put("runId", run.getId().toString());
        String outcome = switch (event) {
            case STARTED -> "started";
            case SUCCEEDED -> "succeeded";
            case NO_MATCHES -> "found no matching files";
            case FAILED -> switch (run.getState()) {
                case PARTIAL_FAILURE -> "finished with failures";
                case STOPPED -> "was stopped";
                case SKIPPED -> "was skipped";
                default -> "failed";
            };
        };
        return new NotificationEvent(NotificationEvent.Type.POLICY_RUN, run.getPolicyId() + ":" + event, run.getOwnerSubject(), run.getOwnerEmail(),
                "Koonj policy " + run.getPolicyName() + " " + outcome, details);
    }
}
