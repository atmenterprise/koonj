package uk.appsthatmatter.koonj.server.service;

import uk.appsthatmatter.koonj.server.entity.TransferJob;
import uk.appsthatmatter.koonj.server.security.ProjectScope;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** One producer enumerates storage while a bounded window of file transfers runs concurrently. */
final class TransferBatch implements AutoCloseable, TransferSink {
    private static final int DISCOVERY_BATCH = 64;
    private static final int PROGRESS_BATCH = 16;
    private static final long MIN_FILE_WEIGHT = 1024L * 1024;
    private final List<Work> discovered = new ArrayList<>(DISCOVERY_BATCH);
    private final List<String> errors = new ArrayList<>();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final ExecutorCompletionService<Result> completed = new ExecutorCompletionService<>(executor);
    private final JobService jobs;
    private final TransferJob job;
    private final JobService.HandledPaths handled;
    private final TransferThrottle throttle;
    private final int maxFiles;
    private final long byteBudget;
    private int active;
    private long activeBytes;
    private int processed;
    private String firstFailedPath;
    private String firstFailureReason;
    private long transferred;
    private long byteAdjustment;
    private int plannedFiles;
    private long plannedBytes;

    /** The planned counts come from counting the selection first, so totals only change when storage changes meanwhile. */
    TransferBatch(JobService jobs, TransferThrottle throttle, TransferJob job, int maxFiles, long byteBudget, JobService.HandledPaths handled,
                  int plannedFiles, long plannedBytes) {
        this.jobs = jobs;
        this.throttle = throttle;
        this.plannedFiles = plannedFiles;
        this.plannedBytes = plannedBytes;
        this.job = job;
        this.handled = handled;
        this.maxFiles = maxFiles;
        this.byteBudget = byteBudget;
    }

    @Override
    public void add(String path, long size, Transfer transfer) {
        jobs.checkpoint(job);
        discovered.add(new Work(path, size, transfer));
        if (discovered.size() == DISCOVERY_BATCH) submitDiscovered();
    }

    @Override
    public void selectionFailed(String path, String reason) {
        jobs.checkpoint(job);
        plan(1, 0);
        jobs.selectionFailed(job, path, reason);
    }

    void submitDiscovered() {
        if (discovered.isEmpty()) return;
        var completedPaths = handled.sourcePaths(discovered.stream().map(Work::path).toList());
        discovered.removeIf(file -> completedPaths.contains(file.path()));
        if (discovered.isEmpty()) return;
        plan(discovered.size(), discovered.stream().mapToLong(Work::size).sum());
        for (var file : discovered) {
            jobs.checkpoint(job);
            if (jobs.hasWaitingInteractiveJob()) {
                drain();
                jobs.checkpoint(job);
                jobs.runWaitingInteractiveJobs();
            }
            long weight = Math.min(byteBudget, Math.max(MIN_FILE_WEIGHT, file.size()));
            while (active >= maxFiles || activeBytes + weight > byteBudget) {
                reap();
                jobs.checkpoint(job);
            }
            var slot = slot();
            try {
                jobs.beginFile(job, file.path());
                UUID projectId = job.getProjectId();
                completed.submit(() -> ProjectScope.call(projectId, () -> {
                    try {
                        return new Result(file.path(), weight, file.transfer().run(), file.size(), null);
                    } catch (IOException | RuntimeException failure) {
                        return new Result(file.path(), weight, 0, file.size(), StorageErrors.describe(failure));
                    } finally {
                        throttle.release(slot);
                    }
                }));
            } catch (RuntimeException failure) {
                throttle.release(slot);
                throw failure;
            }
            active++;
            activeBytes += weight;
        }
        discovered.clear();
    }

    /** Waits until the file limits of both connections leave room for one more file. */
    private TransferThrottle.Slot slot() {
        while (true) {
            jobs.checkpoint(job);
            jobs.requireOpen(job);
            var slot = throttle.acquire(job);
            if (slot != null) return slot;
            if (active > 0) {
                reap();
                continue;
            }
            jobs.runWaitingInteractiveJobs();
            try {
                TimeUnit.SECONDS.sleep(1);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for a file limit", failure);
            }
        }
    }

    /** Uses the counted totals first and only grows them for items that appeared after counting. */
    private void plan(int files, long bytes) {
        int extraFiles = Math.max(0, files - plannedFiles);
        long extraBytes = Math.max(0, bytes - plannedBytes);
        plannedFiles = Math.max(0, plannedFiles - files);
        plannedBytes = Math.max(0, plannedBytes - bytes);
        if (extraFiles > 0 || extraBytes > 0) jobs.planTransferBatch(job, extraFiles, extraBytes);
    }

    /** Removes counted items that disappeared from storage before the transfer reached them. */
    void reconcilePlan() {
        if (plannedFiles > 0 || plannedBytes > 0) jobs.planTransferBatch(job, -plannedFiles, -plannedBytes);
        plannedFiles = 0;
        plannedBytes = 0;
    }

    private void reap() {
        try {
            Result result = completed.take().get();
            active--;
            activeBytes -= result.weight();
            jobs.endFile(job, result.path());
            processed++;
            if (result.error() == null) {
                transferred += result.bytes();
                byteAdjustment += result.bytes() - result.estimatedBytes();
            } else {
                if (errors.isEmpty()) {
                    firstFailedPath = result.path();
                    firstFailureReason = result.error();
                }
                errors.add(result.path() + ": " + result.error());
            }
            if (processed == PROGRESS_BATCH || active == 0) saveProgress();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for file transfers", failure);
        } catch (ExecutionException failure) {
            active--;
            throw new IllegalStateException("File transfer worker failed", failure.getCause());
        }
    }

    private void saveProgress() {
        if (processed == 0) return;
        jobs.transferProgress(job, processed, transferred, byteAdjustment, errors, firstFailedPath, firstFailureReason);
        processed = 0;
        transferred = 0;
        byteAdjustment = 0;
        errors.clear();
        firstFailedPath = null;
        firstFailureReason = null;
    }

    private void drain() {
        while (active > 0) reap();
        saveProgress();
    }

    @Override
    public void close() {
        // Pause and stop leave the accumulated but unsubmitted files for the next execution.
        try { drain(); } finally { executor.close(); }
    }

    @FunctionalInterface
    interface Transfer {
        long run() throws IOException;
    }

    private record Work(String path, long size, Transfer transfer) {}

    private record Result(String path, long weight, long bytes, long estimatedBytes, String error) {}
}
