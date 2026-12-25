package uk.appsthatmatter.koonj.server.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import uk.appsthatmatter.koonj.server.entity.AutomationPolicy;
import uk.appsthatmatter.koonj.server.entity.PolicyEvent;
import uk.appsthatmatter.koonj.server.entity.PolicyRun;
import uk.appsthatmatter.koonj.server.entity.PolicyRun.State;
import uk.appsthatmatter.koonj.server.entity.PolicyRun.Trigger;
import uk.appsthatmatter.koonj.server.entity.TransferJob;
import uk.appsthatmatter.koonj.server.entity.TransferPlan;
import uk.appsthatmatter.koonj.server.notification.NotificationOutboxWriter;
import uk.appsthatmatter.koonj.server.notification.PolicyNotification;
import uk.appsthatmatter.koonj.server.repository.AutomationPolicyRepository;
import uk.appsthatmatter.koonj.server.repository.PolicyRunRepository;
import uk.appsthatmatter.koonj.server.repository.ProjectRepository;
import uk.appsthatmatter.koonj.server.repository.TransferJobRepository;
import uk.appsthatmatter.koonj.server.security.JobActor;
import uk.appsthatmatter.koonj.server.security.ProjectScope;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Starts policies when they are due and works through their files, one job at a time. Everything it needs is in the
 * database and changes under a row lock, so it survives a restart and several servers can run it at once. Where a run and
 * its job are both locked, the run comes first.
 */
@Component
public class PolicyScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(PolicyScheduler.class);
    /** A run that is later than this, for example because the server was down, is skipped until its next time. */
    static final Duration MAX_DELAY = Duration.ofHours(1);
    static final Duration MAX_WAIT = Duration.ofHours(6);
    private static final int MAX_REASON = 500;
    private static final Set<TransferJob.Status> STOPPABLE = EnumSet.of(TransferJob.Status.PENDING, TransferJob.Status.RUNNING,
            TransferJob.Status.PAUSING, TransferJob.Status.PAUSED);

    private final AutomationPolicyRepository policies;
    private final PolicyRunRepository runs;
    private final TransferJobRepository jobs;
    private final ProjectRepository projects;
    private final PolicySelection selection;
    private final CatalogScanService catalog;
    private final FileTransferService transfers;
    private final JobService control;
    private final NotificationOutboxWriter notifications;
    private final TransactionTemplate transaction;

    PolicyScheduler(AutomationPolicyRepository policies, PolicyRunRepository runs, TransferJobRepository jobs, ProjectRepository projects,
                    PolicySelection selection, CatalogScanService catalog, FileTransferService transfers, JobService control,
                    NotificationOutboxWriter notifications, TransactionTemplate transaction) {
        this.policies = policies;
        this.runs = runs;
        this.jobs = jobs;
        this.projects = projects;
        this.selection = selection;
        this.catalog = catalog;
        this.transfers = transfers;
        this.control = control;
        this.notifications = notifications;
        this.transaction = transaction;
    }

    // A cron trigger, because fixed-delay tasks share one thread with the heartbeat of the transfer worker.
    @Scheduled(cron = "${koonj.policies.check-cron}")
    void check() { check(Instant.now()); }

    void check(Instant now) {
        for (var policy : policies.due(now)) {
            guarded("start policy", policy.getId(), policy.getProjectId(), () -> startDue(policy.getId(), now));
        }
        for (var run : runs.unfinished(State.ACTIVE)) {
            guarded("continue policy run", run.getId(), run.getProjectId(), () -> advance(run.getId(), now));
        }
    }

    private static void guarded(String action, UUID id, UUID projectId, Runnable work) {
        try {
            ProjectScope.run(projectId, work);
        } catch (RuntimeException failure) {
            LOG.warn("Could not {} {}", action, id, failure);
        }
    }

    private void startDue(UUID policyId, Instant now) {
        transaction.executeWithoutResult(status -> {
            var policy = policies.lock(policyId, ProjectScope.id()).orElse(null);
            // Another server may have started it since it was listed.
            if (policy == null || !policy.isEnabled() || policy.getNextRunAt() == null || policy.getNextRunAt().isAfter(now)) return;
            Instant due = policy.getNextRunAt();
            policy.setNextRunAt(PolicySchedule.parse(policy.getCron(), policy.getZone()).next(now));
            if (runs.existsByPolicyIdAndStateIn(policyId, State.ACTIVE)) {
                boolean reported = runs.findFirstByPolicyIdOrderByCreatedAtDesc(policyId).filter(last -> last.getState() == State.SKIPPED).isPresent();
                if (!reported) skip(policy, due, now, "The previous run was still active. Koonj skips further runs until it ends.");
            } else if (due.plus(MAX_DELAY).isBefore(now)) {
                skip(policy, due, now, "Koonj was not running at the scheduled time.");
            } else {
                begin(policy, Trigger.SCHEDULE, due, null, now);
            }
        });
    }

    private void skip(AutomationPolicy policy, Instant due, Instant now, String reason) {
        var run = create(policy, Trigger.SCHEDULE, due, null, now);
        finish(run, State.SKIPPED, reason, now);
        runs.save(run);
    }

    private PolicyRun begin(AutomationPolicy policy, Trigger trigger, Instant due, String startedBy, Instant now) {
        var run = runs.save(create(policy, trigger, due, startedBy, now));
        publish(run, PolicyEvent.STARTED);
        return run;
    }

    private static PolicyRun create(AutomationPolicy policy, Trigger trigger, Instant due, String startedBy, Instant now) {
        var run = new PolicyRun();
        run.setPolicyId(policy.getId());
        run.setProjectId(policy.getProjectId());
        run.setPolicyName(policy.getName());
        run.setDefinition(policy.getDefinition());
        run.setTrigger(trigger);
        run.setState(State.WAITING);
        run.setScheduledFor(due);
        run.setTriggeredBy(startedBy);
        run.setOwnerSubject(policy.getOwnerSubject());
        run.setOwnerEmail(policy.getOwnerEmail());
        run.setCreatedAt(now);
        return run;
    }

    /** Starts a policy now, whether or not it is on. */
    PolicyRun runNow(UUID policyId) {
        Instant now = Instant.now();
        UUID id = transaction.execute(status -> {
            var policy = policies.lock(policyId, ProjectScope.id()).orElseThrow(PolicyService::missingPolicy);
            if (runs.existsByPolicyIdAndStateIn(policyId, State.ACTIVE)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "This policy is already running");
            }
            return begin(policy, Trigger.MANUAL, null, Objects.requireNonNullElse(JobActor.current(), "System"), now).getId();
        });
        advance(id, now);
        return runs.findById(id).orElseThrow();
    }

    /** Ends a run after the file it is working on. */
    PolicyRun stop(UUID runId) {
        transaction.executeWithoutResult(status -> {
            var run = runs.lock(runId, ProjectScope.id()).orElseThrow(PolicyService::missingRun);
            if (!run.getState().active()) throw new ResponseStatusException(HttpStatus.CONFLICT, "This run has already ended");
            run.setStopRequested(true);
            run.setReason("Stopped by " + Objects.requireNonNullElse(JobActor.current(), "System"));
            if (run.getCurrentJobId() == null) return;
            var job = jobs.lock(run.getCurrentJobId()).orElse(null);
            if (job != null && STOPPABLE.contains(job.getStatus())) control.control(job.getId(), JobService.Action.STOP, false);
        });
        advance(runId, Instant.now());
        return runs.findById(runId).orElseThrow();
    }

    private void advance(UUID runId, Instant now) {
        if (Boolean.TRUE.equals(transaction.execute(status -> settle(runId, now)))) startNext(runId, now);
    }

    /** Counts the job that ended, on its own, so that a problem with the next one cannot undo it. Returns whether to go on. */
    private boolean settle(UUID runId, Instant now) {
        var run = runs.lock(runId, ProjectScope.id()).orElse(null);
        if (run == null || !run.getState().active()) return false;
        if (run.getCurrentJobId() != null) {
            var job = jobs.findByIdAndProjectId(run.getCurrentJobId(), run.getProjectId()).orElse(null);
            if (job == null) {
                finish(run, State.FAILED, "The job of this run no longer exists.", now);
                return false;
            }
            switch (job.getStatus()) {
                case PENDING, RUNNING, PAUSING, PAUSED, STOPPING -> { return false; }
                default -> { }
            }
            run.setCurrentJobId(null);
            boolean scan = job.getOperation() == TransferJob.Operation.SCAN;
            if (scan) {
                run.setScanned(true);
            } else {
                run.setSucceededFiles(run.getSucceededFiles() + Math.max(0, job.getProcessedFiles() - job.getFailedFiles()));
                run.setFailedFiles(run.getFailedFiles() + job.getFailedFiles());
                run.setSkippedFiles(run.getSkippedFiles() + job.getSkippedFiles());
                run.setTransferredBytes(run.getTransferredBytes() + job.getTransferredBytes());
            }
            if (job.getStatus() == TransferJob.Status.STOPPED) {
                finish(run, State.STOPPED, run.isStopRequested() ? run.getReason() : "The job of this run was stopped.", now);
                return false;
            }
            if (job.getStatus() == TransferJob.Status.FAILED && !run.isStopRequested()) {
                String details = job.getDetails() == null ? "" : " " + job.getDetails();
                if (scan) finish(run, State.FAILED, "The source could not be scanned." + details, now);
                else finish(run, run.getSucceededFiles() > 0 ? State.PARTIAL_FAILURE : State.FAILED,
                        "A whole batch failed, so the run ended early." + details, now);
                return false;
            }
        }
        if (run.isStopRequested()) {
            finish(run, State.STOPPED, run.getReason(), now);
            return false;
        }
        return true;
    }

    private void startNext(UUID runId, Instant now) {
        TransferJob job;
        try {
            job = transaction.execute(status -> createNext(runId, now));
        } catch (ResponseStatusException refused) {
            if (HttpStatus.CONFLICT.equals(refused.getStatusCode())) waiting(runId, refused.getReason(), now);
            else failed(runId, refused.getReason(), now);
            return;
        } catch (IllegalArgumentException invalid) {
            failed(runId, invalid.getMessage(), now);
            return;
        } catch (RuntimeException failure) {
            LOG.warn("Could not start the next job of policy run {}", runId, failure);
            waiting(runId, "The next job could not be started. Koonj will try again.", now);
            return;
        }
        // Only now can an embedded worker see the job.
        if (job == null) return;
        if (job.getOperation() == TransferJob.Operation.SCAN) catalog.execute(job);
        else transfers.execute(job);
    }

    private TransferJob createNext(UUID runId, Instant now) {
        var run = runs.lock(runId, ProjectScope.id()).orElse(null);
        if (run == null || !run.getState().active() || run.getCurrentJobId() != null || run.isStopRequested()) return null;
        if (run.getWaitingSince() != null && run.getWaitingSince().plus(MAX_WAIT).isBefore(now)) {
            finish(run, run.getSucceededFiles() > 0 ? State.PARTIAL_FAILURE : State.FAILED,
                    "Gave up after waiting for " + MAX_WAIT.toHours() + " hours. " + run.getReason(), now);
            return null;
        }
        var policy = run.getDefinition();
        var origin = new JobService.PolicyOrigin(run.getId(), run.getPolicyName(), run.getOwnerSubject(), run.getOwnerEmail());
        TransferJob job;
        if (policy.scanFirst() && !run.isScanned()) {
            job = catalog.createForPolicy(policy.sourceConnectionId(), origin);
            run.setState(State.SCANNING);
        } else {
            Instant asOf = run.getCreatedAt();
            if (run.getMatchedFiles() == null) {
                var matching = selection.matching(policy, asOf);
                run.setMatchedFiles(matching.fileCount());
                run.setMatchedBytes(matching.sizeBytes());
            }
            long files = policy.maxFiles() == null ? Long.MAX_VALUE : policy.maxFiles() - run.getSucceededFiles();
            long bytes = policy.maxTransferBytes() == null ? Long.MAX_VALUE : policy.maxTransferBytes() - run.getTransferredBytes();
            if (files <= 0 || bytes <= 0) {
                complete(run, now);
                return null;
            }
            var after = run.getCursorId() == null ? null : new PolicySelection.Cursor(run.getCursorBytes(), run.getCursorId());
            var batch = selection.next(policy, asOf, after, files, bytes);
            if (batch.paths().isEmpty()) {
                complete(run, now);
                return null;
            }
            var unused = policy.archives() ? new TransferPlan.Unused(asOf.minus(policy.minAgeDays(), ChronoUnit.DAYS),
                    policy.basis() == FileActivity.MODIFIED) : null;
            job = transfers.createForPolicy(policy, batch.paths(), unused, origin);
            run.setCursorBytes(batch.last().sizeBytes());
            run.setCursorId(batch.last().id());
            run.setBatches(run.getBatches() + 1);
            run.setState(State.RUNNING);
        }
        run.setCurrentJobId(job.getId());
        run.setWaitingSince(null);
        run.setReason(null);
        return job;
    }

    private void complete(PolicyRun run, Instant now) {
        long tried = run.getSucceededFiles() + run.getFailedFiles() + run.getSkippedFiles();
        var policy = run.getDefinition();
        boolean limited = (policy.maxFiles() != null || policy.maxTransferBytes() != null) && tried < run.getMatchedFiles();
        String reason = !limited ? null : run.getBatches() == 0 ? "Files match, but none fits into the size limit of a run."
                : "The run reached its limit. The next one continues with the remaining files.";
        finish(run, run.getBatches() == 0 ? State.NO_MATCHES : run.getFailedFiles() == 0 ? State.COMPLETED
                : run.getSucceededFiles() > 0 ? State.PARTIAL_FAILURE : State.FAILED, reason, now);
    }

    private void waiting(UUID runId, String reason, Instant now) {
        transaction.executeWithoutResult(status -> runs.lock(runId, ProjectScope.id()).filter(run -> run.getState().active()).ifPresent(run -> {
            run.setState(State.WAITING);
            if (run.getWaitingSince() == null) run.setWaitingSince(now);
            if (!run.isStopRequested()) run.setReason(clip(reason));
        }));
    }

    private void failed(UUID runId, String reason, Instant now) {
        transaction.executeWithoutResult(status -> runs.lock(runId, ProjectScope.id()).filter(run -> run.getState().active())
                .ifPresent(run -> finish(run, run.getSucceededFiles() > 0 ? State.PARTIAL_FAILURE : State.FAILED, reason, now)));
    }

    private void finish(PolicyRun run, State state, String reason, Instant now) {
        run.setState(state);
        run.setReason(clip(reason));
        run.setCompletedAt(now);
        run.setWaitingSince(null);
        publish(run, switch (state) {
            case COMPLETED -> PolicyEvent.SUCCEEDED;
            case NO_MATCHES -> PolicyEvent.NO_MATCHES;
            default -> PolicyEvent.FAILED;
        });
    }

    private static String clip(String reason) {
        return reason == null || reason.length() <= MAX_REASON ? reason : reason.substring(0, MAX_REASON - 1) + "…";
    }

    private void publish(PolicyRun run, PolicyEvent event) {
        var policy = run.getDefinition();
        if (policy.channelIds().isEmpty() || !policy.notifyOn().contains(event)) return;
        String project = projects.findById(run.getProjectId()).map(found -> found.getName()).orElse(null);
        Instant next = policies.findById(run.getPolicyId()).map(AutomationPolicy::getNextRunAt).orElse(null);
        notifications.enqueue(PolicyNotification.of(run, event, project, next), policy.channelIds());
    }
}
