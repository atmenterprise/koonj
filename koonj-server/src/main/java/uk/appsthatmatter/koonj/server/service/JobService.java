package uk.appsthatmatter.koonj.server.service;

import uk.appsthatmatter.koonj.server.security.ProjectScope;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import uk.appsthatmatter.koonj.server.dto.JobResponse;
import uk.appsthatmatter.koonj.server.dto.JobEventResponse;
import uk.appsthatmatter.koonj.server.dto.FileMovementResponse;
import uk.appsthatmatter.koonj.server.dto.PageResponse;
import uk.appsthatmatter.koonj.server.entity.TransferJob;
import uk.appsthatmatter.koonj.server.entity.TransferPlan;
import uk.appsthatmatter.koonj.server.entity.ArchiveMode;
import uk.appsthatmatter.koonj.server.entity.FileMovement;
import uk.appsthatmatter.koonj.server.entity.JobEvent;
import uk.appsthatmatter.koonj.server.entity.JobEvent.Level;
import uk.appsthatmatter.koonj.server.entity.TransferJob.Operation;
import uk.appsthatmatter.koonj.server.entity.TransferJob.Status;
import uk.appsthatmatter.koonj.server.repository.TransferJobRepository;
import uk.appsthatmatter.koonj.server.repository.JobEventRepository;
import uk.appsthatmatter.koonj.server.repository.FileMovementRepository;
import uk.appsthatmatter.koonj.server.repository.StorageConnectionRepository;

import uk.appsthatmatter.koonj.server.notification.JobNotification;
import uk.appsthatmatter.koonj.server.notification.NotificationOutboxWriter;
import uk.appsthatmatter.koonj.notification.NotificationEvent;
import uk.appsthatmatter.koonj.server.security.JobActor;

import java.nio.file.FileSystemException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

@Service
public class JobService {
    private static final Logger LOG = LoggerFactory.getLogger(JobService.class);

    private final TransferJobRepository jobs;
    private final JobEventRepository events;
    private final FileMovementRepository movements;
    private final ObservationRegistry observations;
    private final TransactionTemplate transaction;
    private final NotificationOutboxWriter notificationEvents;
    private final TransferReservations reservations;
    private final boolean distributed;
    private final JdbcTemplate jdbc;
    private final Duration coldPoll;
    private final TransferThrottle throttle;
    private final StorageConnectionRepository connections;
    /** How soon a held job notices that its window was changed. */
    private final Duration holdRecheck;
    private static final DateTimeFormatter HELD_UNTIL = DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.ENGLISH);
    private final AtomicLong peakTransferConcurrency = new AtomicLong();
    public static final int INTERACTIVE = 100;
    static final int BACKGROUND = 5;
    public enum Action {
        PAUSE, RESUME, STOP, RESTART, RETRY;

        public boolean startsWork() { return this == RESUME || this == RESTART || this == RETRY; }
    }
    private final ConcurrentHashMap<UUID, Status> interruptions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Set<String>> activeFiles = new ConcurrentHashMap<>();

    private final AtomicLong sequence = new AtomicLong();
    private final PriorityBlockingQueue<Runnable> pending = new PriorityBlockingQueue<>(11,
            Comparator.comparingInt((Runnable task) -> ((QueuedJob) task).priority()).reversed()
                    .thenComparingLong(task -> ((QueuedJob) task).sequence()));
    private final ThreadPoolExecutor worker;

    JobService(TransferJobRepository jobs, JobEventRepository events, FileMovementRepository movements,
                      ObservationRegistry observations, TransactionTemplate transaction, NotificationOutboxWriter notificationEvents,
                      TransferReservations reservations, JdbcTemplate jdbc,
                      TransferThrottle throttle, StorageConnectionRepository connections,
                      @Value("${koonj.transfer.hold-recheck:60s}") Duration holdRecheck,
                      @Value("${koonj.transfer.rabbit.enabled:false}") boolean distributed,
                      @Value("${koonj.transfer.embedded-jobs:1}") int embeddedJobs,
                      @Value("${koonj.transfer.rabbit.cold-poll:30s}") Duration coldPoll) {
        this.jobs = jobs;
        this.events = events;
        this.movements = movements;
        this.observations = observations;
        this.transaction = transaction;
        this.notificationEvents = notificationEvents;
        this.reservations = reservations;
        this.distributed = distributed;
        this.throttle = throttle;
        this.connections = connections;
        this.holdRecheck = holdRecheck;
        this.jdbc = jdbc;
        this.coldPoll = coldPoll.compareTo(Duration.ofSeconds(1)) < 0 ? Duration.ofSeconds(1) : coldPoll;
        int threads = Math.clamp(embeddedJobs, 1, 32);
        worker = new ThreadPoolExecutor(threads, threads, 0, TimeUnit.SECONDS, pending,
                Thread.ofPlatform().name("koonj-transfer-", 0).factory());
    }

    public TransferJob create(Operation operation, UUID source, UUID target, List<String> paths) {
        return create(operation, source, target, paths, ArchiveMode.COPY, false);
    }

    boolean hasActiveScan(UUID sourceId) {
        return jobs.existsBySourceConnectionIdAndOperationAndStatusIn(sourceId, Operation.SCAN,
                List.of(Status.PENDING, Status.RUNNING, Status.PAUSING, Status.PAUSED, Status.STOPPING));
    }

    boolean scannedAutomaticallySince(UUID sourceId, Instant since) {
        return jobs.existsBySourceConnectionIdAndOperationAndAutomaticTrueAndCreatedAtAfter(sourceId, Operation.SCAN, since);
    }

    public TransferJob create(Operation operation, UUID source, UUID target, List<String> paths,
                              ArchiveMode archiveMode, boolean deleteFromTarget) {
        return create(operation, source, target, paths, archiveMode, deleteFromTarget, BACKGROUND);
    }

    public TransferJob create(Operation operation, UUID source, UUID target, List<String> paths,
                              ArchiveMode archiveMode, boolean deleteFromTarget, int priority) {
        return create(operation, source, target, paths, archiveMode, deleteFromTarget, priority, null, null);
    }

    public TransferJob create(Operation operation, UUID source, UUID target, List<String> paths,
                              ArchiveMode archiveMode, boolean deleteFromTarget, int priority,
                              TransferPlan plan, UUID restartedFrom) {
        TransferJob job = new TransferJob();
        job.setProjectId(ProjectScope.id());
        job.setPriority(priority);
        job.setArchiveMode(archiveMode);
        job.setDeleteFromTarget(deleteFromTarget);
        job.setOperation(operation);
        setActor(job);
        job.setSourceConnectionId(source);
        job.setTargetConnectionId(target);
        job.setRequestedPaths(paths);
        job.setPlan(plan);
        if (plan != null) job.setInteractiveFileId(plan.interactiveFileId());
        job.setRestartedFrom(restartedFrom);
        return submit(job);
    }

    /** Queues a scan. An automatic one belongs to the project rather than to whoever happened to be signed in. */
    TransferJob createScan(UUID source, boolean automatic, boolean acceptEmpty) {
        TransferJob job = new TransferJob();
        job.setProjectId(ProjectScope.id());
        job.setPriority(BACKGROUND);
        job.setOperation(Operation.SCAN);
        job.setSourceConnectionId(source);
        job.setAutomatic(automatic);
        job.setAcceptEmpty(acceptEmpty);
        if (automatic) {
            job.setTriggeredBy("System");
        } else {
            setActor(job);
        }
        return submit(job);
    }

    /** The policy run that a job works for. */
    record PolicyOrigin(UUID runId, String policyName, String ownerSubject, String ownerEmail) {}

    /** Queues a job for a policy. It belongs to the project, like an automatic scan, and its alerts go to the policy's owner. */
    TransferJob createForPolicy(PolicyOrigin origin, Operation operation, UUID source, UUID target, List<String> paths,
                                ArchiveMode archiveMode, TransferPlan plan) {
        TransferJob job = new TransferJob();
        job.setProjectId(ProjectScope.id());
        job.setPriority(BACKGROUND);
        job.setOperation(operation);
        job.setSourceConnectionId(source);
        job.setTargetConnectionId(target);
        job.setRequestedPaths(paths);
        job.setArchiveMode(archiveMode);
        job.setPlan(plan);
        job.setAutomatic(true);
        job.setPolicyRunId(origin.runId());
        job.setTriggeredBy("Policy: " + origin.policyName());
        job.setOwnerSubject(origin.ownerSubject());
        job.setOwnerEmail(origin.ownerEmail());
        return submit(job);
    }

    private static void setActor(TransferJob job) {
        job.setTriggeredBy(Objects.requireNonNullElse(JobActor.current(), "System"));
        job.setTriggeredByName(JobActor.displayName());
        job.setOwnerSubject(JobActor.subject());
        job.setOwnerEmail(JobActor.verifiedEmail());
    }

    private TransferJob submit(TransferJob job) {
        return transaction.execute(status -> {
            TransferJob saved = jobs.saveAndFlush(job);
            reservations.acquire(saved);
            dispatch(saved);
            log(saved.getId(), saved.getCreatedAt(), Level.INFO, null, "Job queued");
            return saved;
        });
    }

    public TransferJob control(UUID id, Action action, boolean canPurge) {
        return transaction.execute(transactionStatus -> {
            TransferJob job = locked(id);
            ProjectScope.require(job.getProjectId(), "Transfer job was not found");
            if (!job.isAutomatic() && !Objects.equals(job.getOwnerSubject(), JobActor.subject())) throw missingJob();
            if (job.getOperation() != Operation.SCAN && job.getPlan() == null) throw conflict("This job has no saved execution plan");
            if (action.startsWork() && job.getOperation() == Operation.ARCHIVE
                    && job.getArchiveMode() == ArchiveMode.PURGE && !canPurge) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Resuming or restarting a purge archive requires the purge permission");
            }
            Status previous = job.getStatus();
            if (action == Action.RESTART || action == Action.RETRY) {
                boolean eligible = previous == Status.STOPPED || (action == Action.RETRY
                        && (previous == Status.FAILED || previous == Status.PARTIAL_FAILURE));
                if (!eligible || job.getRestartedAs() != null) throw conflict("This job cannot be restarted");
                TransferJob replacement = create(job.getOperation(), job.getSourceConnectionId(), job.getTargetConnectionId(),
                        job.getRequestedPaths(), job.getArchiveMode(), job.isDeleteFromTarget(), BACKGROUND, job.getPlan(), id);
                job.setRestartedAs(replacement.getId());
                log(id, Instant.now(), Level.INFO, null, "Restarted as " + replacement.getId() + " by " + actor(),
                        "Restarted as " + replacement.getId());
                return replacement;
            }
            Status next = switch (action) {
                case PAUSE -> {
                    if (previous != Status.PENDING && previous != Status.RUNNING) throw conflict("This job cannot be paused");
                    yield previous == Status.PENDING ? Status.PAUSED : Status.PAUSING;
                }
                case RESUME -> {
                    if (previous != Status.PAUSED) throw conflict("This job is not paused");
                    yield Status.PENDING;
                }
                case STOP -> {
                    if (previous != Status.PENDING && previous != Status.RUNNING && previous != Status.PAUSED
                            && previous != Status.PAUSING) throw conflict("This job cannot be stopped");
                    yield previous == Status.RUNNING || previous == Status.PAUSING ? Status.STOPPING : Status.STOPPED;
                }
                default -> throw new IllegalStateException();
            };
            if (next == Status.PENDING) {
                reservations.acquire(job);
                dispatch(job);
            }
            if (next == Status.PAUSED || next == Status.STOPPED) {
                job.setDispatchAfter(null);
                reservations.release(id);
            }
            job.setStatus(next);
            job.setHeldUntil(null);
            Instant now = Instant.now();
            if (next == Status.STOPPED) job.setCompletedAt(now);
            if (!distributed && (next == Status.PAUSING || next == Status.STOPPING)) interruptions.put(id, next);
            log(id, now, Level.INFO, null, switch (action) {
                case PAUSE -> (next == Status.PAUSING ? "Pause requested by " : "Paused by ") + actor();
                case RESUME -> "Resume requested by " + actor();
                case STOP -> (next == Status.STOPPING ? "Stop requested by " : "Stopped by ") + actor();
                default -> throw new IllegalStateException();
            }, "Control action " + action + " set status to " + next);
            return job;
        });
    }

    public record ArchiveActivity(String currentFile, List<String> requestedPaths, List<String> currentFiles) {}

    public List<ArchiveActivity> activeArchives(UUID connectionId) {
        return jobs.findBySourceConnectionIdAndOperationAndStatusIn(connectionId, Operation.ARCHIVE,
                List.of(Status.RUNNING, Status.PAUSING, Status.STOPPING)).stream()
                .map(job -> {
                    var current = distributed && job.getActivePaths() != null ? job.getActivePaths() : activePaths(job.getId());
                    return new ArchiveActivity(current.isEmpty() ? null : current.getFirst(), List.copyOf(job.getRequestedPaths()), current);
                })
                .toList();
    }

    public void checkpoint(TransferJob job) {
        Status request = interruptions.get(job.getId());
        if (!distributed && request == null) return;
        if (distributed && !shouldCheckControls(job.getId())) return;
        Status persisted = jdbc.queryForObject("select status from transfer_jobs where id = ?",
                (row, number) -> Status.valueOf(row.getString(1)), job.getId());
        if (persisted == Status.PAUSING || persisted == Status.STOPPING) throw new JobInterrupted();
        if (request != null) interruptions.remove(job.getId(), request);
    }

    private final ConcurrentHashMap<UUID, Long> controlChecks = new ConcurrentHashMap<>();

    private boolean shouldCheckControls(UUID id) {
        long now = System.nanoTime();
        var previous = controlChecks.putIfAbsent(id, now);
        return previous == null || (now - previous >= TimeUnit.MILLISECONDS.toNanos(250)
                && controlChecks.replace(id, previous, now));
    }

    private void dispatch(TransferJob job) {
        if (!distributed) return;
        if (job.getDispatchPool() == null) {
            throw new IllegalArgumentException("Distributed transfers require a saved execution plan");
        }
        job.setRecallReadyAt(null);
        job.setDispatchGeneration(UUID.randomUUID());
        job.setDispatchAfter(Instant.now());
    }

    boolean distributed() { return distributed; }

    void coldRestore(TransferJob job, Instant ready) {
        if (distributed) throw new ColdRestorePending(ready);
        update(job, current -> current.setRecallReadyAt(ready));
    }

    void recallAvailable(TransferJob job) {
        if (job.getRecallReadyAt() != null) update(job, current -> current.setRecallReadyAt(null));
    }

    private static final class ColdRestorePending extends RuntimeException {
        final Instant ready;
        ColdRestorePending(Instant ready) { this.ready = ready; }
    }

    private static final class TransferHeld extends RuntimeException {
        final TransferThrottle.Block block;
        TransferHeld(TransferThrottle.Block block) { this.block = block; }
    }

    /** Ends the execution when a connection of the job does not accept transfers now. The job goes on by itself later. */
    void requireOpen(TransferJob job) {
        var block = throttle.blocked(job);
        if (block != null) throw new TransferHeld(block);
    }

    /**
     * Whether a pending job can start. If not, the job is put on hold, or failed when its storage is gone. The caller has
     * locked the job.
     */
    private boolean admit(TransferJob job) {
        var block = throttle.blocked(job);
        if (block != null) {
            hold(job, block);
            return false;
        }
        if (job.getHeldUntil() == null) return true;
        try {
            reservations.acquire(job);
        } catch (ResponseStatusException refused) {
            // Another transfer uses the paths now, or the storage is not back yet.
            if (HttpStatus.CONFLICT.equals(refused.getStatusCode()) || refused.getStatusCode().is5xxServerError()) {
                recheck(job, Instant.now().plus(holdRecheck));
            } else {
                failHeld(job, refused.getReason());
            }
            return false;
        } catch (IllegalArgumentException unusable) {
            failHeld(job, unusable.getMessage());
            return false;
        }
        job.setHeldUntil(null);
        return true;
    }

    /** As {@link #admit}, for a job that a worker claims. A job that leaves its hold is dispatched again first. */
    boolean admitClaim(TransferJob job) {
        boolean held = job.getHeldUntil() != null;
        if (!admit(job)) return false;
        // Claiming takes more locks, in an order that must not follow the ones taken to reserve paths.
        if (held) recheck(job, Instant.now());
        return !held;
    }

    /** Puts a job aside like a pause does, without its reservations, so that files below its folders can still be recalled. */
    private void hold(TransferJob job, TransferThrottle.Block block) {
        Instant now = Instant.now();
        if (job.getHeldUntil() == null) {
            String name = connections.findById(block.connectionId()).map(found -> found.getName()).orElse("a connection");
            var until = HELD_UNTIL.format(block.until().atZone(block.zone()));
            log(job.getId(), now, Level.INFO, null, "Waiting until " + until + " (" + block.zone().getId() + "). Transfers on " + name + " are blocked",
                    "Held until " + block.until() + " by the transfer windows of connection " + block.connectionId());
        }
        job.setStatus(Status.PENDING);
        job.setHeldUntil(block.until());
        reservations.release(job.getId());
        Instant next = now.plus(holdRecheck);
        recheck(job, block.until().isBefore(next) ? block.until() : next);
    }

    private void recheck(TransferJob job, Instant when) {
        if (!distributed) return;
        job.setDispatchGeneration(UUID.randomUUID());
        job.setDispatchAfter(when);
    }

    private void failHeld(TransferJob job, String reason) {
        Instant now = Instant.now();
        job.setStatus(Status.FAILED);
        job.setHeldUntil(null);
        job.setDispatchAfter(null);
        job.setCompletedAt(now);
        appendError(job, reason);
        log(job.getId(), now, Level.ERROR, null, reason);
        if (job.getOperation() != Operation.SCAN) publishNotification(NotificationEvent.Type.TRANSFER_FAILED, job, null, reason);
    }

    TransferJob interactiveJob(UUID fileId, boolean activeOnly) {
        return (activeOnly ? jobs.findFirstByProjectIdAndInteractiveFileIdAndStatusInOrderByCreatedAtDesc(
                ProjectScope.id(), fileId, List.of(Status.PENDING, Status.RUNNING))
                : jobs.findFirstByProjectIdAndInteractiveFileIdOrderByCreatedAtDesc(ProjectScope.id(), fileId)).orElse(null);
    }

    TransferJob recallStatus(UUID id) {
        return jobs.findByIdAndProjectId(id, ProjectScope.id()).orElseThrow(JobService::missingJob);
    }

    public void beginFile(TransferJob job, String path) {
        checkpoint(job);
        activeFiles.computeIfAbsent(job.getId(), ignored -> ConcurrentHashMap.newKeySet()).add(path);
        peakTransferConcurrency.accumulateAndGet(activeTransferCount(), Math::max);
    }

    public long sampleTransferConcurrency() {
        long localPeak = Math.max(peakTransferConcurrency.getAndSet(0), activeTransferCount());
        if (!distributed) return localPeak;
        Long clusterActive = jdbc.queryForObject("""
                select coalesce(sum(jsonb_array_length(active_paths)), 0)
                from transfer_jobs where worker_attempt is not null
                """, Long.class);
        return Math.max(localPeak, clusterActive == null ? 0 : clusterActive);
    }

    List<String> activePaths(UUID id) {
        return activeFiles.getOrDefault(id, Set.of()).stream().sorted().toList();
    }

    void publishActivePaths(TransferJob attempt, List<String> paths) {
        update(attempt, current -> {
            if (attempt.getWorkerAttempt().equals(current.getWorkerAttempt())) current.setActivePaths(paths);
        });
    }

    private long activeTransferCount() {
        return activeFiles.values().stream().mapToLong(Set::size).sum();
    }

    void endFile(TransferJob job, String path) {
        var current = activeFiles.get(job.getId());
        if (current != null) current.remove(path);
    }

    final class HandledPaths {
        private final TransferJob job;
        private final Set<UUID> history;
        private final Set<String> failedSelections;

        HandledPaths(TransferJob job, Set<UUID> history, Set<String> failedSelections) {
            this.job = job;
            this.history = history;
            this.failedSelections = failedSelections;
        }

        /** Looks up handled paths without recording restarted items as skipped. */
        Set<String> previouslyHandled(List<String> paths) {
            if (history.isEmpty() || paths.isEmpty()) return Set.of();
            return new HashSet<>(movements.handledSourcePaths(job.getSourceConnectionId(), paths, history, job.getId()));
        }

        Set<String> sourcePaths(List<String> paths) {
            var handled = previouslyHandled(paths);
            if (job.getRestartedFrom() != null && !handled.isEmpty()) {
                int alreadyCounted = history.contains(job.getId())
                        ? new HashSet<>(movements.handledSourcePaths(job.getSourceConnectionId(), handled, Set.of(job.getId()), job.getId())).size()
                        : 0;
                skipped(job, handled.size() - alreadyCounted);
            }
            return handled;
        }

        boolean hasSourceFolder(String folder) {
            return !history.isEmpty() && !movements.handledSourceFolder(job.getSourceConnectionId(), prefixPattern(folder),
                    history, job.getId(), PageRequest.ofSize(1)).isEmpty();
        }

        boolean hasTargetFolder(String folder) {
            return !history.isEmpty() && !movements.handledTargetFolder(job.getTargetConnectionId(), prefixPattern(folder),
                    history, job.getId(), PageRequest.ofSize(1)).isEmpty();
        }

        Set<String> failedSelections() { return failedSelections; }
    }

    HandledPaths handledPaths(TransferJob job) {
        var history = new HashSet<UUID>();
        if (job.getProcessedFiles() > 0) history.add(job.getId());
        for (UUID previous = job.getRestartedFrom(); previous != null && history.add(previous);) {
            previous = jobs.findById(previous).map(TransferJob::getRestartedFrom).orElse(null);
        }
        return new HandledPaths(job, history, job.getFailedFiles() > 0
                ? new HashSet<>(events.failedPaths(job.getId())) : Set.of());
    }

    static String prefixPattern(String folder) {
        return folder.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    private static class JobInterrupted extends RuntimeException {}

    private static String actor() { return Objects.requireNonNullElse(JobActor.current(), "System"); }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    private TransferJob locked(UUID id) {
        return jobs.lock(id).orElseThrow(JobService::missingJob);
    }

    private void update(TransferJob job, Consumer<TransferJob> change) {
        transaction.executeWithoutResult(status -> change.accept(locked(job.getId())));
    }

    public JobResponse get(UUID id) {
        return JobResponse.from(jobs.visible(id, ProjectScope.id(), JobActor.subject())
                .orElseThrow(JobService::missingJob));
    }

    public PageResponse<JobResponse> list(Pageable pageable) {
        return PageResponse.from(jobs.visible(ProjectScope.id(), JobActor.subject(), pageable).map(JobResponse::from));
    }

    public PageResponse<JobEventResponse> events(UUID jobId, boolean errorsOnly, Pageable page) {
        requireJob(jobId);
        var result = errorsOnly ? events.findByJobIdAndLevelOrderByIdAsc(jobId, Level.ERROR, page)
                : events.findByJobIdOrderByIdAsc(jobId, page);
        return PageResponse.from(result.map(JobEventResponse::from));
    }

    public PageResponse<FileMovementResponse> fileResults(UUID jobId, boolean failedOnly, Pageable page) {
        requireJob(jobId);
        var result = failedOnly ? movements.findByJobIdAndOutcomeOrderByIdAsc(jobId, FileMovement.Outcome.FAILED, page)
                : movements.findByJobIdOrderByIdAsc(jobId, page);
        return PageResponse.from(result.map(FileMovementResponse::from));
    }

    private void requireJob(UUID jobId) {
        if (jobs.visible(jobId, ProjectScope.id(), JobActor.subject()).isEmpty()) throw missingJob();
    }

    private static ResponseStatusException missingJob() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Transfer job was not found");
    }

    void log(UUID jobId, Instant recordedAt, Level level, String path, String message) {
        log(jobId, recordedAt, level, path, message, message);
    }

    private void log(UUID jobId, Instant recordedAt, Level level, String path, String message, String logMessage) {
        var event = new JobEvent();
        event.setJobId(jobId);
        event.setRecordedAt(recordedAt);
        event.setLevel(level);
        event.setPath(path);
        event.setMessage(message);
        events.save(event);
        var entry = switch (level) {
            case INFO -> LOG.atInfo();
            case WARNING -> LOG.atWarn();
            case ERROR -> LOG.atError();
        };
        entry.addKeyValue("job.id", jobId).log("Job {}: {}", jobId, logMessage);
    }

    public CompletableFuture<JobResponse> execute(TransferJob job, JobWork work) {
        var completion = new CompletableFuture<JobResponse>();
        if (distributed) return CompletableFuture.failedFuture(new IllegalStateException("Use a durable transfer execution plan"));
        enqueue(job, work, completion);
        return completion;
    }

    private void enqueue(TransferJob job, JobWork work, CompletableFuture<JobResponse> completion) {
        worker.execute(new QueuedJob(job.getPriority(), sequence.getAndIncrement(), () -> ProjectScope.run(job.getProjectId(), () -> {
            try {
                Instant next = runEmbedded(job.getId(), work);
                if (next != null) {
                    // Leaves the worker to other jobs until then.
                    long delay = Math.max(0, Duration.between(Instant.now(), next).toMillis());
                    CompletableFuture.delayedExecutor(delay, TimeUnit.MILLISECONDS).execute(() -> enqueue(job, work, completion));
                    return;
                }
                completion.complete(JobResponse.from(jobs.findByIdAndProjectId(job.getId(), job.getProjectId())
                        .orElseThrow(JobService::missingJob)));
            } catch (RuntimeException failure) {
                LOG.atError().addKeyValue("job.id", job.getId())
                        .log("Job {} could not finalize embedded execution ({})", job.getId(), failure.getClass().getName());
                completion.completeExceptionally(failure);
            }
        })));
    }

    // Yield only between complete files so another transfer cannot race an atomic replacement.
    void runWaitingInteractiveJobs() {
        while (pending.peek() instanceof QueuedJob next && next.priority() == INTERACTIVE && pending.remove(next)) {
            next.run();
        }
    }

    boolean hasWaitingInteractiveJob() {
        return pending.peek() instanceof QueuedJob next && next.priority() == INTERACTIVE;
    }

    @PreDestroy
    void shutdown() {
        worker.shutdownNow();
    }

    private record QueuedJob(int priority, long sequence, Runnable task) implements Runnable {
        @Override
        public void run() { task.run(); }
    }

    /** Returns when to try again if the job is on hold, or {@code null} once it has ended. */
    private Instant runEmbedded(UUID id, JobWork work) {
        TransferJob job = transaction.execute(status -> {
            TransferJob current = locked(id);
            if (current.getStatus() != Status.PENDING || !admit(current)) return null;
            started(current);
            return current;
        });
        if (job != null) runClaimed(job, work);
        Instant next = Instant.now().plus(holdRecheck);
        return jobs.findById(id).filter(current -> current.getStatus() == Status.PENDING).map(TransferJob::getHeldUntil)
                .map(until -> until.isAfter(Instant.now()) && until.isBefore(next) ? until : next).orElse(null);
    }

    void started(TransferJob job) {
        job.setStatus(Status.RUNNING);
        job.setSkippedFiles(0);
        Instant now = Instant.now();
        boolean resumed = job.getStartedAt() != null;
        if (!resumed) job.setStartedAt(now);
        log(job.getId(), now, Level.INFO, null, resumed ? "Execution resumed" : "Execution started");
    }

    void runClaimed(TransferJob job, JobWork work) {
        UUID id = job.getId();
        LOG.atDebug().addKeyValue("job.id", id).log("Running job {} operation {}", id, job.getOperation());
        Observation activity = Observation.createNotStarted("koonj.job.execution", observations)
                .lowCardinalityKeyValue("operation", job.getOperation().name());
        try {
            activity.start();
            String executionError = null;
            String executionFailureType = null;
            String executionPath = null;
            boolean interrupted = false;
            Instant coldReady = null;
            TransferThrottle.Block block = null;
            try {
                checkpoint(job);
                work.run(job);
            } catch (ColdRestorePending waiting) {
                coldReady = waiting.ready;
            } catch (TransferHeld held) {
                block = held.block;
            } catch (JobInterrupted pauseOrStop) {
                interrupted = true;
            } catch (Exception failure) {
                executionError = StorageErrors.describe(failure);
                executionFailureType = failure.getClass().getName();
                if (failure instanceof FileSystemException filesystem) executionPath = filesystem.getFile();
            }
            String error = executionError;
            String failureType = executionFailureType;
            String path = executionPath;
            boolean yielded = interrupted;
            Instant readyForRecall = coldReady;
            var blocked = block;
            Status outcome = transaction.execute(status -> {
                TransferJob current = locked(id);
                Instant now = Instant.now();
                boolean controlRequested = current.getStatus() == Status.PAUSING || current.getStatus() == Status.STOPPING;
                if (!Objects.equals(current.getWorkerAttempt(), job.getWorkerAttempt())) {
                    throw new IllegalStateException("Transfer attempt no longer owns this job");
                }
                current.setWorkerAttempt(null);
                current.setWorkerInstance(null);
                current.setWorkerHeartbeat(null);
                current.setActivePaths(null);
                if (readyForRecall != null && !controlRequested) {
                    if (current.getRecallReadyAt() == null) {
                        current.setRecallReadyAt(readyForRecall);
                        log(id, now, Level.INFO, null, "Waiting for S3 cold storage restore");
                    }
                    current.setStatus(Status.PENDING);
                    current.setDispatchGeneration(UUID.randomUUID());
                    current.setDispatchAfter(now.plus(coldPoll));
                    return Status.PENDING;
                }
                if (blocked != null && !controlRequested) {
                    activeFiles.remove(id);
                    hold(current, blocked);
                    return Status.PENDING;
                }
                Status next = (yielded || (controlRequested && error == null))
                        ? (current.getStatus() == Status.STOPPING ? Status.STOPPED : Status.PAUSED)
                        : error != null ? Status.FAILED : current.getFailedFiles() == 0 ? Status.COMPLETED
                        : current.getProcessedFiles() > current.getFailedFiles() ? Status.PARTIAL_FAILURE : Status.FAILED;
                current.setStatus(next);
                reservations.release(id);
                if (next != Status.PAUSED) current.setCompletedAt(now);
                if (error != null) {
                    appendError(current, error);
                    log(id, now, Level.ERROR, path, error, "Execution failed (" + failureType + ")");
                }
                String result = switch (next) {
                    case COMPLETED -> "Execution completed";
                    case PARTIAL_FAILURE -> "Execution completed with failures";
                    case FAILED -> "Execution failed";
                    case PAUSED -> "Execution paused";
                    case STOPPED -> "Execution stopped";
                    default -> throw new IllegalStateException("Job has no terminal status");
                };
                interruptions.remove(id);
                activeFiles.remove(id);
                log(id, now, next == Status.FAILED || next == Status.PARTIAL_FAILURE ? Level.WARNING : Level.INFO, null, result);
                if (next == Status.COMPLETED || next == Status.PARTIAL_FAILURE || (next == Status.FAILED && error == null)) {
                    current.setScannedFileCount(job.getScannedFileCount());
                    // A policy reports its whole run instead of each batch.
                    if (current.getPolicyRunId() == null) {
                        publishNotification(NotificationEvent.Type.LARGE_BATCH_COMPLETED, current, null, null);
                    }
                }
                if (next == Status.FAILED && current.getOperation() != Operation.SCAN) {
                    publishNotification(NotificationEvent.Type.TRANSFER_FAILED, current, path,
                            error == null ? current.getDetails() : error);
                }
                return next;
            });
            activity.lowCardinalityKeyValue("outcome", outcome.name());
        } catch (RuntimeException failure) {
            activity.lowCardinalityKeyValue("outcome", "FAILED");
            throw failure;
        } finally {
            controlChecks.remove(id);
            activity.stop();
        }
    }

    void publishNotification(NotificationEvent.Type type, TransferJob job, String path, String reason) {
        notificationEvents.enqueue(JobNotification.job(type, job, path, reason));
    }

    public void progress(TransferJob job, long successfulBytes, String error) {
        update(job, current -> {
            increment(current, successfulBytes, error);
            if (error != null && current.getOperation() != Operation.SCAN) {
                publishNotification(NotificationEvent.Type.TRANSFER_FAILED, current, null, error);
            }
        });
        activeFiles.remove(job.getId());
    }

    void planTransferBatch(TransferJob job, int files, long bytes) {
        update(job, current -> {
            current.setTotalFiles(current.getTotalFiles() + files);
            current.setTotalBytes(current.getTotalBytes() + bytes);
        });
    }

    void skipped(TransferJob job, int count) {
        if (count > 0) update(job, current -> current.setSkippedFiles(current.getSkippedFiles() + count));
    }

    void discoveringTransferItems(TransferJob job) {
        update(job, current -> log(job.getId(), Instant.now(), Level.INFO, null, "Counting selected files"));
    }

    /** Sets the totals to the items already processed plus every remaining item of the user's selection. */
    void initializeTransferTotals(TransferJob job, int remainingFiles, long remainingBytes) {
        update(job, current -> {
            current.setTotalFiles(current.getProcessedFiles() + remainingFiles);
            current.setTotalBytes(current.getTransferredBytes() + remainingBytes);
            log(job.getId(), Instant.now(), Level.INFO, null,
                    "Discovered " + remainingFiles + " transfer items (" + remainingBytes + " bytes) to process");
        });
    }

    void transferProgress(TransferJob job, int processed, long bytes, long byteAdjustment, List<String> errors, String failedPath, String failureReason) {
        update(job, current -> {
            current.setTotalBytes(current.getTotalBytes() + byteAdjustment);
            current.setProcessedFiles(current.getProcessedFiles() + processed);
            current.setTransferredBytes(current.getTransferredBytes() + bytes);
            current.setFailedFiles(current.getFailedFiles() + errors.size());
            errors.forEach(error -> appendError(current, error));
            if (!errors.isEmpty()) publishNotification(NotificationEvent.Type.TRANSFER_FAILED, current, failedPath, failureReason);
        });
        LOG.atTrace().addKeyValue("job.id", job.getId()).log("Job {} processed {} transfer items and {} bytes in a batch",
                job.getId(), processed, bytes);
        if (!errors.isEmpty()) {
            LOG.atError().addKeyValue("job.id", job.getId()).log("Job {} had {} failed transfer items in a batch",
                    job.getId(), errors.size());
        }
    }

    private void increment(TransferJob current, long successfulBytes, String error) {
        current.setProcessedFiles(current.getProcessedFiles() + 1);
        current.setTransferredBytes(current.getTransferredBytes() + successfulBytes);
        if (error != null) {
            current.setFailedFiles(current.getFailedFiles() + 1);
            appendError(current, error);
        }
    }

    public void totals(TransferJob job, int count, long bytes) {
        update(job, current -> {
            current.setTotalFiles(count);
            current.setTotalBytes(bytes);
            String items = job.getOperation() == Operation.SCAN ? " catalog entries" : " transfer items";
            log(job.getId(), Instant.now(), Level.INFO, null, "Discovered " + count + items + " (" + bytes + " bytes)");
        });
    }

    public void selectionFailed(TransferJob job, String path, String reason) {
        update(job, current -> {
            increment(current, 0, path + ": " + reason);
            log(job.getId(), Instant.now(), Level.ERROR, path, reason, "Could not process a selected path");
            if (current.getOperation() != Operation.SCAN) {
                publishNotification(NotificationEvent.Type.TRANSFER_FAILED, current, path, reason);
            }
        });
    }

    public void scanned(TransferJob job, int entries, int files) {
        update(job, current -> current.setProcessedFiles(entries));
        job.setScannedFileCount(files);
        LOG.atTrace().addKeyValue("job.id", job.getId()).log("Job {} scanned {} entries including {} files",
                job.getId(), entries, files);
    }

    private void appendError(TransferJob job, String error) {
        String existing = job.getDetails();
        if (existing != null && existing.length() >= 8000) return;
        String message = error.substring(0, Math.min(error.length(), 2000));
        job.setDetails(existing == null ? message : existing + "\n" + message);
    }

    @FunctionalInterface
    public interface JobWork {
        void run(TransferJob job) throws Exception;
    }
}
