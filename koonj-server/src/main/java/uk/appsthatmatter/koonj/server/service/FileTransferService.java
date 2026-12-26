package uk.appsthatmatter.koonj.server.service;

import uk.appsthatmatter.storage.connector.api.util.Checksums;
import uk.appsthatmatter.storage.connector.api.storage.StorageTier;
import uk.appsthatmatter.storage.connector.api.storage.ProviderChecksum;
import uk.appsthatmatter.koonj.server.connectorruntime.StorageConnectors;
import uk.appsthatmatter.koonj.server.security.ProjectScope;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.transaction.support.TransactionTemplate;
import uk.appsthatmatter.koonj.server.connector.*;
import uk.appsthatmatter.koonj.server.dto.JobResponse;
import uk.appsthatmatter.koonj.server.dto.TransferRequest;
import uk.appsthatmatter.koonj.server.entity.*;
import uk.appsthatmatter.koonj.server.entity.TransferJob.Operation;
import uk.appsthatmatter.koonj.server.repository.FileMetadataRepository;
import uk.appsthatmatter.koonj.server.repository.FileMovementRepository;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.Collectors;

@Service
public class FileTransferService {
    private static final PageRequest RECALL_LINK_BATCH = PageRequest.of(0, 1000);
    /** Classes and tiers that must be restored before they can be read, on connectors with cold tiers. */
    private static final Set<String> RESTORE_REQUIRED = Set.of("ARCHIVE", "GLACIER", "DEEP_ARCHIVE");
    private static final List<String> PROVIDER_ALGORITHMS =
            List.of(ProviderChecksum.SHA256, ProviderChecksum.MD5, ProviderChecksum.CRC32C);
    private final ConnectionService connections;
    private final StorageConnectors connectors;
    private final FileMetadataRepository files;
    private final FileMovementRepository movements;
    private final CatalogScanService catalog;
    private final JobService jobs;
    private final TransactionTemplate transaction;
    private final int maxParallelFiles;
    private final long inFlightBytes;
    private final TransferReservations reservations;
    private final TransferThrottle throttle;
    /** Most files packed into one compressed file, which bounds the memory its list of files takes. */
    private static final int MAX_BUNDLE_FILES = 100_000;
    /** Compression is bound by the processor, unlike other transfers, so fewer run at once. */
    private final Semaphore compressions = new Semaphore(Math.max(1, Runtime.getRuntime().availableProcessors() / 2));

    FileTransferService(ConnectionService connections, StorageConnectors connectors,
                               FileMetadataRepository files, FileMovementRepository movements, CatalogScanService catalog, JobService jobs,
                               TransactionTemplate transaction, TransferReservations reservations, TransferThrottle throttle,
                               @Value("${koonj.transfer.max-parallel-files:24}") int maxParallelFiles,
                               @Value("${koonj.transfer.in-flight-mib:512}") long inFlightMiB) {
        this.connections = connections;
        this.connectors = connectors;
        this.files = files;
        this.movements = movements;
        this.catalog = catalog;
        this.jobs = jobs;
        this.transaction = transaction;
        this.reservations = reservations;
        this.throttle = throttle;
        this.maxParallelFiles = Math.clamp(maxParallelFiles, 1, 64);
        this.inFlightBytes = Math.clamp(inFlightMiB, 16, 65536) * 1024L * 1024;
    }

    public JobResponse submit(Operation operation, TransferRequest request) {
        Endpoints endpoints = endpoints(operation, request.sourceConnectionId(), request.targetConnectionId());
        boolean archive = operation == Operation.ARCHIVE;
        String storageClass = storageClass(request.storageClass(), archive, endpoints);
        Compression compression = request.compression();
        if (compression != null && !archive) throw new IllegalArgumentException("Compression is only supported for archive");
        if (request.extract() && archive) throw new IllegalArgumentException("Extraction is only supported for recall");
        Map<String, String> restorePaths = new HashMap<>();
        Set<String> paths = new LinkedHashSet<>();
        Set<String> targetFolders = new LinkedHashSet<>();
        if (request.targetFolderPaths() != null && !request.targetFolderPaths().isEmpty()) {
            if (archive) throw new IllegalArgumentException("Mounted folder selections are only supported for recall");
            for (String folder : request.targetFolderPaths()) {
                String path = transferPath(folder);
                if (!path.endsWith("/") && !folder.equals("/")) {
                    throw new IllegalArgumentException("Provide a mounted folder ending in /, or / for the storage root");
                }
                targetFolders.add(path);
            }
        }
        if (request.paths() != null) request.paths().stream().map(FileTransferService::transferPath).forEach(paths::add);
        Set<String> exactPaths = new HashSet<>();
        if (request.fileIds() != null) {
            for (UUID id : request.fileIds()) {
                FileMetadata selected = files.findByIdAndConnectionProjectId(id, ProjectScope.id()).orElseThrow(() ->
                        new IllegalArgumentException("Unknown catalog file ID " + id));
                String path = resolveFileId(operation, endpoints, selected, restorePaths);
                exactPaths.add(path);
                paths.add(path);
            }
        }
        if (paths.isEmpty() && targetFolders.isEmpty()) throw new IllegalArgumentException("Provide at least one path, folder, or file ID");
        if (compression != null) {
            if (paths.contains("")) throw new IllegalArgumentException("Select a file or folder to compress, not the whole storage");
            dropNested(paths);
            exactPaths.retainAll(paths);
        }
        Set<String> requestedPaths = new LinkedHashSet<>();
        java.util.stream.Stream.concat(paths.stream(), targetFolders.stream())
                .map(path -> path.isEmpty() ? "/" : path).forEach(requestedPaths::add);
        var plan = new TransferPlan(storageClass, List.copyOf(paths), List.copyOf(targetFolders), restorePaths, exactPaths, null, null,
                compression, request.extract());
        TransferJob job = jobs.create(operation, request.sourceConnectionId(), request.targetConnectionId(),
                List.copyOf(requestedPaths), request.archiveMode(), request.deleteFromTarget(), JobService.BACKGROUND, plan, null);
        JobResponse accepted = JobResponse.from(job);
        execute(job);
        return accepted;
    }

    /** Leaves out what another selected folder already contains, so that nothing is packed twice. */
    private static void dropNested(Set<String> paths) {
        paths.removeIf(path -> !path.endsWith("/") && paths.contains(path + "/"));
        var selected = paths.stream().map(StoragePaths::trimTrailingSlashes).collect(Collectors.toSet());
        paths.removeIf(path -> {
            for (int slash = path.indexOf('/'); slash >= 0 && slash < path.length() - 1; slash = path.indexOf('/', slash + 1)) {
                if (selected.contains(path.substring(0, slash))) return true;
            }
            return false;
        });
    }

    private static String storageClass(String requested, boolean archive, Endpoints endpoints) {
        String storageClass = requested == null || requested.isBlank() ? null : requested.strip().toUpperCase(Locale.ROOT);
        if (storageClass != null && !storageClass.matches("[A-Z][A-Z0-9_]{0,63}")) {
            throw new IllegalArgumentException("Invalid storage class");
        }
        // Archive reads every object back to verify its SHA-256, so it cannot write to a tier that needs a restore.
        if (archive && storageClass != null && endpoints.writer().capabilities().coldTiers()
                && RESTORE_REQUIRED.contains(storageClass)) {
            throw new IllegalArgumentException("Archive requires a storage class available for immediate SHA-256 verification");
        }
        return storageClass;
    }

    /** Archives cataloged files that were selected by age. Files used since are skipped when the job reaches them. */
    JobResponse archiveUnused(UUID sourceId, UUID targetId, List<String> paths, String storageClass, ArchiveMode mode,
                              TransferPlan.Unused unused) {
        var endpoints = endpoints(Operation.ARCHIVE, sourceId, targetId);
        var plan = new TransferPlan(storageClass(storageClass, true, endpoints), paths, List.of(), Map.of(), Set.copyOf(paths), null, unused);
        TransferJob job = jobs.create(Operation.ARCHIVE, sourceId, targetId, paths, mode, false, JobService.BACKGROUND, plan, null);
        JobResponse accepted = JobResponse.from(job);
        execute(job);
        return accepted;
    }

    /** Checks that a policy's connections can do its work, and returns its storage class in the form jobs use. */
    String checkPolicy(PolicyDefinition policy) {
        var endpoints = endpoints(policy.operation(), policy.sourceConnectionId(), policy.targetConnectionId());
        return storageClass(policy.archives() ? policy.storageClass() : null, policy.archives(), endpoints);
    }

    /**
     * Queues one batch for a policy. The caller executes it once its own transaction has committed.
     *
     * @param paths where each selected file belongs on the mounted storage, by its archive key
     * @param unused leaves out files used since they were selected for an archive
     */
    TransferJob createForPolicy(PolicyDefinition policy, Map<String, String> paths, TransferPlan.Unused unused,
                                JobService.PolicyOrigin origin) {
        String storageClass = checkPolicy(policy);
        var keys = List.copyOf(paths.keySet());
        var plan = new TransferPlan(storageClass, keys, List.of(), policy.archives() ? Map.of() : paths, Set.copyOf(keys), null, unused);
        return jobs.createForPolicy(origin, policy.operation(), policy.sourceConnectionId(), policy.targetConnectionId(), keys,
                policy.archiveMode(), plan);
    }

    public void execute(TransferJob job) {
        if (!jobs.distributed()) jobs.execute(job, this::transfer);
    }

    public record RecallResult(String status, Instant estimatedReadyAt) {}

    public RecallResult recallSync(UUID fileId, int timeoutSeconds) {
        FileMetadata file = file(fileId);
        if (isLocal(file)) return new RecallResult("RECALLED", null);
        if (file.getEntryType() != EntryType.SYMLINK || file.getTargetConnection() == null || file.getS3Key() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "File ID has no mounted archive reference");
        }
        Endpoints endpoints = endpoints(Operation.RECALL, file.getTargetConnection().getId(), file.getConnection().getId());
        String key = resolveFileId(Operation.RECALL, endpoints, file, new HashMap<>());
        TransferJob job = jobs.interactiveJob(fileId, true);
        if (job == null) {
            var plan = new TransferPlan("STANDARD", List.of(key), List.of(), Map.of(key, file.getRelativePath()), Set.of(key), fileId, null);
            Instant submittedAt = Instant.now();
            try {
                job = jobs.create(Operation.RECALL, endpoints.source().getId(), endpoints.target().getId(),
                        List.of(key), ArchiveMode.COPY, false, JobService.INTERACTIVE, plan, null);
                execute(job);
            } catch (ResponseStatusException conflict) {
                if (!HttpStatus.CONFLICT.equals(conflict.getStatusCode())) throw conflict;
                job = jobs.interactiveJob(fileId, true);
                if (job == null) {
                    if (isLocal(file(fileId))) return new RecallResult("RECALLED", null);
                    job = jobs.interactiveJob(fileId, false);
                    if (job == null || job.getCompletedAt() == null || job.getCompletedAt().isBefore(submittedAt)) throw conflict;
                }
            }
        }
        return awaitRecall(job.getId(), timeoutSeconds);
    }

    private RecallResult awaitRecall(UUID id, int timeoutSeconds) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        try {
            while (true) {
                var job = jobs.recallStatus(id);
                switch (job.getStatus()) {
                    case COMPLETED -> {
                        Instant ready = job.getRecallReadyAt();
                        return new RecallResult(ready == null ? "RECALLED" : "RESTORING_GLACIER", ready);
                    }
                    case FAILED, PARTIAL_FAILURE, PAUSED, STOPPED -> throw new ResponseStatusException(
                            HttpStatus.BAD_GATEWAY, "Recall failed or was interrupted");
                    case PENDING, RUNNING -> {
                        if (job.getRecallReadyAt() != null) {
                            return new RecallResult("RESTORING_GLACIER", job.getRecallReadyAt());
                        }
                    }
                    default -> { }
                }
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "Recall is still queued or running");
                TimeUnit.NANOSECONDS.sleep(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(250)));
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Recall wait interrupted", failure);
        }
    }

    private FileMetadata file(UUID id) {
        return files.findByIdAndConnectionProjectId(id, ProjectScope.id()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown file ID"));
    }

    private static boolean isLocal(FileMetadata file) {
        return file.getEntryType() == EntryType.FILE && file.getStorageState() == StorageState.LOCAL_ONLY;
    }

    private static boolean matchesArchiveLink(FileMetadata file, StorageConnection bucket, String key, String target) {
        return s3Uri(bucket, key).equals(target)
                || (file.getId() != null && (StoragePaths.ARCHIVE_REFERENCE + file.getId()).equals(target)
                    && file.getTargetConnection() != null && file.getTargetConnection().getId().equals(bucket.getId())
                    && key.equals(file.getS3Key()));
    }

    private static String transferPath(String requested) {
        String path = StoragePaths.selection(requested);
        return !path.isEmpty() && requested.endsWith("/") ? path + "/" : path;
    }

    private String resolveFileId(Operation operation, Endpoints endpoints, FileMetadata file, Map<String, String> restorePaths) {
        if (file.getConnection().getId().equals(endpoints.source().getId()) && file.getEntryType() == EntryType.FILE) {
            return file.getRelativePath();
        }
        if (operation == Operation.RECALL && file.getConnection().getId().equals(endpoints.target().getId())
                && file.getEntryType() == EntryType.SYMLINK && file.getSymlinkTarget() != null) {
            UUID boundTarget = file.getTargetConnection() == null ? null : file.getTargetConnection().getId();
            String key = recallKey(endpoints.source(), file.getId(), boundTarget, file.getSymlinkTarget(), file.getS3Key());
            if (key != null) {
                bindRestorePath(restorePaths, key, file.getRelativePath());
                return key;
            }
        }
        throw new IllegalArgumentException("Catalog file ID is not transferable between the selected connections");
    }

    static String recallKey(StorageConnection bucket, UUID id, UUID boundTarget, String reference, String objectKey) {
        if (reference == null || (boundTarget != null && !bucket.getId().equals(boundTarget))) return null;
        String prefix = s3Uri(bucket, "");
        String key = reference.startsWith(prefix) ? reference.substring(prefix.length())
                : boundTarget != null && (StoragePaths.ARCHIVE_REFERENCE + id).equals(reference) ? objectKey : null;
        if (key == null) return null;
        StoragePaths.requireSafe(key);
        if (key.isEmpty() || StoragePaths.isArchiveStagingKey(key)) {
            throw new IllegalArgumentException("Invalid archive object key");
        }
        return key;
    }

    private static void bindRestorePath(Map<String, String> restorePaths, String key, String relativePath) {
        String previous = restorePaths.putIfAbsent(key, relativePath);
        if (previous != null && !previous.equals(relativePath)) {
            throw new IllegalArgumentException("Select one source symlink per archived object");
        }
    }

    private Endpoints endpoints(Operation operation, UUID sourceId, UUID targetId) {
        StorageConnection source = connections.active(sourceId);
        StorageConnection target = connections.active(targetId);
        StorageConnector reader;
        StorageConnector writer;
        try {
            reader = connectors.resolve(source);
            writer = connectors.resolve(target);
        } catch (IOException unavailable) {
            throw new IllegalArgumentException(unavailable.getMessage());
        }
        boolean archive = operation == Operation.ARCHIVE;
        if (archive && (source.getRole() == StorageRole.TARGET || target.getRole() == StorageRole.SOURCE)) {
            throw new IllegalArgumentException("Source and target connection roles must permit archiving");
        }
        boolean supported = archive ? reader.archiveSource() && writer.archiveTarget()
                : reader.archiveTarget() && writer.archiveSource();
        if (!supported) {
            throw new IllegalArgumentException("Archive requires a mounted source and an archive target; recall requires an archive target and a mounted destination");
        }
        return new Endpoints(source, reader, target, writer);
    }

    void transfer(TransferJob job) {
        Endpoints endpoints = endpoints(job.getOperation(), job.getSourceConnectionId(), job.getTargetConnectionId())
                .throttled(job, throttle);
        TransferPlan plan = job.getPlan();
        var footprint = reservations.footprint(job, endpoints.source(), endpoints.target());
        if (plan.interactiveFileId() != null) {
            FileMetadata current = file(plan.interactiveFileId());
            if (isLocal(current)) {
                jobs.recallAvailable(job);
                jobs.skipped(job, 1);
                return;
            }
            String key = plan.sourcePaths().getFirst();
            String path = current.getRelativePath();
            if (!key.equals(resolveFileId(Operation.RECALL, endpoints, current, new HashMap<>()))
                    || !path.equals(plan.restorePaths().get(key)) || !footprint.covers(key, path)) {
                throw new IllegalStateException("Archive reference changed while recall was queued");
            }
            Optional<Instant> ready;
            try {
                ready = endpoints.reader().requestColdRestore(endpoints.source(), key);
            } catch (IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
            if (ready.isPresent()) {
                jobs.coldRestore(job, ready.get());
                return;
            }
            jobs.recallAvailable(job);
        }
        var restorePaths = new HashMap<>(plan.restorePaths());
        var handled = jobs.handledPaths(job);
        var unavailable = new LinkedHashMap<String, String>();
        var folders = new LinkedHashMap<String, String>();
        var selectedFiles = new LinkedHashMap<String, ScannedFileInfo>();
        var restoreKeys = new HashMap<String, String>();
        Set<String> requested = new LinkedHashSet<>(plan.targetFolders());
        List<String> mountedFolders = requested.stream()
                .filter(folder -> !handled.failedSelections().contains(folder))
                .filter(folder -> folder.isEmpty() || !coveredByFolder(requested, folder.substring(0, folder.length() - 1)))
                .toList();
        validateRecallAliases(job, endpoints, mountedFolders, restorePaths);
        restorePaths.forEach((key, path) -> requireFootprint(footprint, key, path));
        restorePaths.forEach((key, path) -> {
            String previous = restoreKeys.putIfAbsent(path, key);
            if (previous != null && !previous.equals(key)) {
                throw new IllegalArgumentException("Several archive keys resolve to the same mounted path: " + path);
            }
        });
        int skipped = 0;
        for (String path : plan.sourcePaths()) {
            jobs.checkpoint(job);
            if (handled.failedSelections().contains(path)) continue;
            if (!path.endsWith("/") && handled.sourcePaths(List.of(path)).contains(path)) continue;
            try {
                if (path.isEmpty() || path.endsWith("/")) {
                    folders.putIfAbsent(path, path);
                    continue;
                }
                Optional<ScannedFileInfo> file = exact(endpoints.reader(), endpoints.source(), path)
                        .filter(item -> item.entryType() == EntryType.FILE);
                if (file.isPresent() && plan.unused() != null && usedSince(plan.unused(), endpoints.source(), file.get())) {
                    if (skipUsed(job, endpoints.source(), file.get())) skipped++;
                } else if (file.isPresent()) selectedFiles.put(path, file.get());
                else if (plan.exactPaths().contains(path)) unavailable.put(path, "No regular files found");
                else folders.putIfAbsent(path.isEmpty() ? "" : path + "/", path);
            } catch (IOException | software.amazon.awssdk.core.exception.SdkException failure) {
                unavailable.put(path, StorageErrors.describe(failure));
            }
        }

        jobs.skipped(job, skipped);

        var selection = new Selection(job, endpoints, plan, footprint, restorePaths, restoreKeys, mountedFolders,
                unavailable, folders, selectedFiles, handled);
        // Count the whole user selection before transferring so progress shows the real total from the start.
        jobs.discoveringTransferItems(job);
        var count = new TransferCount(handled);
        enumerate(selection, count);
        count.flush();
        jobs.initializeTransferTotals(job, count.files(), count.bytes());
        try (var batch = new TransferBatch(jobs, throttle, job, maxParallelFiles, inFlightBytes, handled, count.files(), count.bytes())) {
            enumerate(selection, batch);
            batch.submitDiscovered();
            batch.reconcilePlan();
        }
    }

    private boolean usedSince(TransferPlan.Unused unused, StorageConnection source, ScannedFileInfo found) {
        return FileActivity.usedSince(unused, found, catalog.entry(source, found.relativePath()));
    }

    /** Updates the catalog so that the file is no longer offered. Returns false if an earlier run of the job did. */
    private boolean skipUsed(TransferJob job, StorageConnection source, ScannedFileInfo found) {
        if (!catalog.refresh(catalog.entry(source, found.relativePath()), found)) return false;
        jobs.log(job.getId(), Instant.now(), JobEvent.Level.INFO, found.relativePath(), "Skipped because the file was used since the last scan");
        return true;
    }

    private record Selection(TransferJob job, Endpoints endpoints, TransferPlan plan, TransferReservations.Footprint footprint,
                             Map<String, String> restorePaths, Map<String, String> restoreKeys, List<String> mountedFolders,
                             Map<String, String> unavailable, Map<String, String> folders,
                             Map<String, ScannedFileInfo> selectedFiles, JobService.HandledPaths handled) {}

    /** Visits every transfer item and failed selection of the job, in the same order for counting and transferring. */
    private void enumerate(Selection selection, TransferSink sink) {
        TransferJob job = selection.job();
        Endpoints endpoints = selection.endpoints();
        TransferPlan plan = selection.plan();
        var footprint = selection.footprint();
        var restorePaths = selection.restorePaths();
        var unavailable = selection.unavailable();
        var folders = selection.folders();
        var selectedFiles = selection.selectedFiles();
        var handled = selection.handled();
        Consumer<ScannedFileInfo> enqueue = file -> {
            String key = file.relativePath();
            String target = restorePaths.getOrDefault(key, key);
            if (plan.compression() != null) {
                requireFootprint(footprint, key, plan.compression().bundlePath(key));
                sink.add(key, file.sizeBytes(), () -> archiveBundle(job, endpoints, key));
                return;
            }
            requireFootprint(footprint, key, target);
            sink.add(key, file.sizeBytes(),
                    () -> move(job, endpoints, file, target, plan.storageClass(), selection.restoreKeys().get(target), false));
        };
        for (String folder : selection.mountedFolders()) {
            boolean matched = visitRecallLinks(job, endpoints, folder, false, (link, key) -> {
                if (selectedFiles.containsKey(key) || unavailable.containsKey(key)
                        || coveredByFolder(folders.keySet(), key)) return;
                String target = link.getRelativePath();
                requireFootprint(footprint, key, target);
                if (!key.equals(target) && !target.equals(restorePaths.get(key))) {
                    throw new IllegalStateException("Recall alias changed after planning. Submit the recall again.");
                }
                var hint = new ScannedFileInfo(key, link.getSizeBytes(), null, null);
                sink.add(key, hint.sizeBytes(), () -> move(job, endpoints, hint, target, plan.storageClass(), null, true));
            });
            if (!matched && !handled.hasTargetFolder(folder)) {
                sink.selectionFailed(folder, "No archived links found for the selected S3 connection");
            }
        }
        unavailable.forEach(sink::selectionFailed);
        selectedFiles.values().forEach(enqueue);
        for (String folder : folders.keySet()) {
            String prefix = folder.isEmpty() ? folder : folder.substring(0, folder.length() - 1);
            if (!folder.isEmpty() && coveredByFolder(folders.keySet(), prefix)) continue;
            boolean[] matched = {false};
            long[] folderBytes = {0};
            try {
                endpoints.reader().visitFolderFiles(endpoints.source(), folder, file -> {
                    jobs.checkpoint(job);
                    String key = file.relativePath();
                    if (file.entryType() != EntryType.FILE || !key.startsWith(folder)) return;
                    matched[0] = true;
                    folderBytes[0] += file.sizeBytes();
                    if (plan.compression() != null) return;
                    if (!selectedFiles.containsKey(key)) enqueue.accept(file);
                });
                if (matched[0] && plan.compression() != null) {
                    // A copy that finished in an earlier run is done. A purge may still have originals to remove.
                    if (job.getArchiveMode() == ArchiveMode.COPY && handled.hasSourceFolder(folder)) continue;
                    requireFootprint(footprint, folder, plan.compression().bundlePath(folder));
                    sink.add(folder, folderBytes[0], () -> archiveBundle(job, endpoints, folder));
                }
                if (!matched[0] && !handled.hasSourceFolder(folder)) {
                    sink.selectionFailed(folders.get(folder), "No regular files found");
                }
            } catch (IOException | software.amazon.awssdk.core.exception.SdkException failure) {
                sink.selectionFailed(folders.get(folder), StorageErrors.describe(failure));
            }
        }
    }

    private static void requireFootprint(TransferReservations.Footprint footprint, String key, String path) {
        if (!footprint.covers(key, path)) {
            throw new IllegalStateException("Storage paths changed after reservation. Submit the transfer again.");
        }
    }

    private static boolean coveredByFolder(Set<String> folders, String path) {
        if (folders.contains("")) return true;
        for (int slash = path.indexOf('/'); slash >= 0; slash = path.indexOf('/', slash + 1)) {
            if (folders.contains(path.substring(0, slash + 1))) return true;
        }
        return false;
    }

    private long move(TransferJob job, Endpoints endpoints, ScannedFileInfo found, String targetPath, String storageClass,
                      String reservedSourceKey, boolean refreshSource) throws IOException {
        boolean archive = job.getOperation() == Operation.ARCHIVE;
        var movement = movement(job, endpoints, found.relativePath(), targetPath, found.sizeBytes());
        try {
            if (reservedSourceKey != null && !reservedSourceKey.equals(found.relativePath())) {
                throw new IOException("Recall destination is reserved for another archive key");
            }
            StoragePaths.requireSafe(found.relativePath());
            if (StoragePaths.isArchiveStagingKey(found.relativePath())) throw new IOException("Path is reserved for archive staging");
            if (refreshSource) {
                found = exact(endpoints.reader(), endpoints.source(), found.relativePath())
                        .filter(file -> file.entryType() == EntryType.FILE)
                        .orElseThrow(() -> new IOException("Archive object was not found"));
                movement.setSizeBytes(found.sizeBytes());
            }
            var unused = job.getPlan().unused();
            if (unused != null) {
                // Earlier files in the job can take hours, so the first check may be old by now.
                found = exact(endpoints.reader(), endpoints.source(), found.relativePath())
                        .filter(file -> file.entryType() == EntryType.FILE)
                        .orElseThrow(() -> new IOException("Source file was removed after it was selected"));
                movement.setSizeBytes(found.sizeBytes());
                if (usedSince(unused, endpoints.source(), found)) {
                    catalog.refresh(catalog.entry(endpoints.source(), found.relativePath()), found);
                    throw new IOException("File was used after it was selected, so it was left in place");
                }
            }
            if (archive) archive(endpoints, found, storageClass, job.getArchiveMode(), movement);
            else if (!job.getPlan().extract() || !recallAndExtract(job, endpoints, found, targetPath, movement)) {
                recall(endpoints, found, targetPath, job.isDeleteFromTarget(), movement, true);
            }
            return found.sizeBytes();
        } catch (IOException | RuntimeException failure) {
            recordFailed(movement, failure);
            throw failure;
        }
    }

    private static FileMovement movement(TransferJob job, Endpoints endpoints, String sourcePath, String targetPath, long size) {
        var movement = new FileMovement();
        movement.setJobId(job.getId());
        movement.setOperation(job.getOperation() == Operation.ARCHIVE
                ? job.getArchiveMode() == ArchiveMode.PURGE ? FileMovement.Operation.ARCHIVE_PURGE : FileMovement.Operation.ARCHIVE_COPY
                : FileMovement.Operation.RECALL);
        movement.setSourceConnectionId(endpoints.source().getId());
        movement.setSourceLocation(endpoints.source().getName());
        movement.setSourcePath(sourcePath);
        movement.setTargetConnectionId(endpoints.target().getId());
        movement.setTargetLocation(endpoints.target().getName());
        movement.setTargetPath(targetPath);
        movement.setSizeBytes(size);
        return movement;
    }

    private void recordFailed(FileMovement movement, Exception failure) {
        // A rolled-back verification may have obtained an ID before the transaction failed.
        movement.setId(null);
        movement.setArchiveRemoved(false);
        movement.setError(StorageErrors.describe(failure));
        movement.setOutcome(FileMovement.Outcome.FAILED);
        movement.setRecordedAt(Instant.now());
        movements.save(movement);
    }

    private void recordVerified(FileMovement movement, Instant now) {
        if (movement.getSourceChecksum() == null || !movement.getSourceChecksum().equals(movement.getTargetChecksum())) {
            throw new IllegalStateException("A verified movement requires matching SHA-256 checksums");
        }
        movement.setOutcome(FileMovement.Outcome.VERIFIED);
        movement.setRecordedAt(now);
        movements.save(movement);
    }

    private void validateRecallAliases(TransferJob job, Endpoints endpoints, List<String> folders,
                                       Map<String, String> restorePaths) {
        // Normal archive links use the same path on both tiers. Only exceptions need their own routing table.
        for (String folder : folders) {
            visitRecallLinks(job, endpoints, folder, true, (link, key) -> {
                if (!link.getRelativePath().equals(key)) bindRestorePath(restorePaths, key, link.getRelativePath());
            });
        }
        if (folders.isEmpty()) return;
        Set<String> scopes = Set.copyOf(folders);
        for (var route : restorePaths.entrySet()) {
            String key = route.getKey();
            if (key.equals(route.getValue()) || !coveredByFolder(scopes, key)) continue;
            files.findByConnectionIdAndRelativePath(endpoints.target().getId(), key).ifPresent(file -> {
                UUID binding = file.getTargetConnection() == null ? null : file.getTargetConnection().getId();
                if (file.getEntryType() == EntryType.SYMLINK && key.equals(recallKey(endpoints.source(), file.getId(),
                        binding, file.getSymlinkTarget(), file.getS3Key()))) {
                    throw new IllegalArgumentException("Select one source symlink per archived object");
                }
            });
        }
    }

    private boolean visitRecallLinks(TransferJob job, Endpoints endpoints, String folder, boolean aliasesOnly,
                                     BiConsumer<FileMetadataRepository.RecallLink, String> visitor) {
        String pattern = JobService.prefixPattern(folder);
        String after = "";
        List<FileMetadataRepository.RecallLink> page;
        boolean matched = false;
        do {
            jobs.checkpoint(job);
            page = files.recallLinks(endpoints.target().getId(), pattern, after, aliasesOnly, RECALL_LINK_BATCH);
            for (var link : page) {
                after = link.getRelativePath();
                if (!after.startsWith(folder)) continue;
                String key;
                try {
                    key = recallKey(endpoints.source(), link.getId(), link.getTargetId(), link.getSymlinkTarget(), link.getS3Key());
                } catch (IllegalArgumentException invalidReference) {
                    continue;
                }
                if (key == null) continue;
                visitor.accept(link, key);
                matched = true;
            }
        } while (page.size() == RECALL_LINK_BATCH.getPageSize());
        return matched;
    }

    private void archive(Endpoints endpoints, ScannedFileInfo found, String storageClass, ArchiveMode mode, FileMovement movement)
            throws IOException {
        String path = found.relativePath();
        StorageConnection mounted = endpoints.source();
        StorageConnection bucket = endpoints.target();
        StorageConnector source = endpoints.reader();
        StorageConnector s3 = endpoints.writer();
        if (files.findByTargetConnectionIdAndS3Key(bucket.getId(), path).stream()
                .anyMatch(binding -> !binding.getConnection().getId().equals(mounted.getId()))) {
            throw new IOException("Archive key already belongs to another source connection");
        }

        FileMetadata local = catalog.entry(mounted, path);
        CatalogScanService.updatePhysical(local, found);
        // Seen before the archive reads the file, so this is still someone else's access.
        CatalogScanService.recordAccess(local, found);
        local.setStorageState(StorageState.ARCHIVING);
        local.setErrorMessage(null);
        files.save(local);

        try {
            publish(endpoints, path, found.sizeBytes(), null, storageClass, movement, () -> source.openReadStream(mounted, path),
                    () -> checksum(s3, bucket, path), (object, checksum) -> {
                if (mode == ArchiveMode.PURGE) {
                    if (!checksum.equals(checksum(source, mounted, path))) throw new IOException("Source changed during archive");
                    source.replaceWithSymlink(mounted, path, StoragePaths.ARCHIVE_REFERENCE + local.getId(), () -> {
                        ScannedFileInfo link = exact(source, mounted, path).filter(item -> item.entryType() == EntryType.SYMLINK)
                                .orElseThrow(() -> new IOException("Archive symbolic link was not created"));
                        movement.setSymlinkReference(link.symlinkTarget());
                        recordArchive(local, bucket, object, new ScannedFileInfo(path, found.sizeBytes(),
                                found.lastModifiedAt(), null, EntryType.SYMLINK, link.symlinkTarget()), checksum, mode, movement);
                    });
                } else {
                    ScannedFileInfo physical = exact(source, mounted, path).filter(item -> item.entryType() == EntryType.FILE)
                            .orElseThrow(() -> new IOException("Source file disappeared during archive"));
                    if (!physical.samePhysical(found)) throw new IOException("Source changed during archive");
                    recordArchive(local, bucket, object, physical, checksum, mode, movement);
                }
            });
        } catch (IOException | RuntimeException failure) {
            markFailed(source, mounted, path, failure);
            throw failure;
        }
    }

    @FunctionalInterface
    private interface Content { InputStream open() throws IOException; }

    /** Reads a published object back, checks it, and returns its SHA-256. */
    @FunctionalInterface
    private interface Readback { String checksum() throws IOException; }

    @FunctionalInterface
    private interface PublishCommit { void run(ScannedFileInfo object, String checksum) throws IOException; }

    /**
     * Writes {@code length} bytes to {@code key} through a verified staging object, then runs {@code commit}. Puts the
     * previous object back, or removes the new one, when anything fails.
     *
     * @param expected the SHA-256 the content must have, or {@code null} to take it from the content
     */
    private void publish(Endpoints endpoints, String key, long length, String expected, String storageClass, FileMovement movement,
                         Content content, Readback readback, PublishCommit commit) throws IOException {
        StorageConnection bucket = endpoints.target();
        StorageConnector s3 = endpoints.writer();
        String staging = StoragePaths.ARCHIVE_STAGING_PREFIX + UUID.randomUUID();
        String backup = staging + "-previous";
        Optional<ScannedFileInfo> previous = Optional.empty();
        boolean publishAttempted = false;
        boolean preserveBackup = false;
        String backupChecksum = null;
        try {
            previous = exact(s3, bucket, key);
            if (previous.isPresent()) {
                ScannedFileInfo prior = previous.get();
                MessageDigest digest = sha256();
                try (var stream = new DigestInputStream(s3.openReadStream(bucket, key), digest)) {
                    s3.writeStream(bucket, backup, stream, prior.sizeBytes(), null);
                }
                backupChecksum = encode(digest.digest());
                FileMetadata known = catalog.entry(bucket, key);
                boolean knownVersion = prior.sizeBytes() == known.getSizeBytes()
                        && Objects.equals(prior.lastModifiedAt(), known.getLastModifiedAt());
                if ((knownVersion && known.getChecksumSha256() != null && !backupChecksum.equals(known.getChecksumSha256()))
                        || !backupChecksum.equals(checksum(s3, bucket, backup))) {
                    throw new IOException("Existing archive backup checksum mismatch");
                }
            }

            var tracked = Checksums.track(content.open(), PROVIDER_ALGORITHMS);
            try (var stream = tracked) {
                s3.writeStream(bucket, staging, stream, length, null);
            }
            String checksum = tracked.checksums().stream()
                    .filter(item -> item.algorithm().equals(ProviderChecksum.SHA256)).findFirst().orElseThrow().value();
            movement.setSourceChecksum(checksum);
            if (expected != null && !expected.equals(checksum)) throw new IOException("Source changed during archive");
            if (!checksum.equals(checksum(s3, bucket, staging))) throw new IOException("Archive checksum mismatch");

            publishAttempted = true;
            try (InputStream verified = verifying(s3.openReadStream(bucket, staging), checksum)) {
                s3.writeStream(bucket, key, verified, length, storageClass);
            }
            movement.setTargetChecksum(readback.checksum());
            if (!checksum.equals(movement.getTargetChecksum())) throw new IOException("Published archive checksum mismatch");
            // Koonj's SHA-256 is the source of truth; where the provider keeps its own checksums, they must agree.
            var mismatched = Checksums.mismatches(tracked.checksums(), s3.providerChecksums(bucket, key));
            if (!mismatched.isEmpty()) {
                throw new IOException("Storage provider " + String.join(", ", mismatched) + " checksum mismatch");
            }
            commit.run(exact(s3, bucket, key)
                    .orElseThrow(() -> new IOException("Uploaded archive object could not be found")), checksum);
        } catch (IOException | RuntimeException failure) {
            if (publishAttempted) {
                if (previous.isEmpty()) suppress(failure, () -> s3.deleteFile(bucket, key));
                else {
                    ScannedFileInfo prior = previous.get();
                    try (InputStream stream = verifying(s3.openReadStream(bucket, backup), backupChecksum)) {
                        s3.writeStream(bucket, key, stream, prior.sizeBytes(), prior.storageClass());
                    } catch (IOException | RuntimeException rollback) {
                        preserveBackup = true;
                        failure.addSuppressed(rollback);
                        System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,
                                "Could not restore previous archive. Backup retained at " + backup, rollback);
                    }
                }
            }
            throw failure;
        } finally {
            removeStaging(s3, bucket, staging);
            if (previous.isPresent() && !preserveBackup) removeStaging(s3, bucket, backup);
        }
    }

    /** The files of one packed file, with the SHA-256 of each and of the packed file itself. */
    private record Bundle(List<ScannedFileInfo> files, Map<String, String> checksums, long length, String checksum, long originalBytes) {}

    /** Packs a file, or a folder given with a trailing slash, into one object. Originals are only removed once that is recorded. */
    private long archiveBundle(TransferJob job, Endpoints endpoints, String path) throws IOException {
        Compression format = job.getPlan().compression();
        String key = format.bundlePath(path);
        var movement = movement(job, endpoints, path, key, 0);
        movement.setCompression(format);
        try {
            StoragePaths.requireSafe(key);
            StorageConnection mounted = endpoints.source();
            StorageConnection bucket = endpoints.target();
            StorageConnector source = endpoints.reader();
            boolean purge = job.getArchiveMode() == ArchiveMode.PURGE;
            if (files.findByTargetConnectionIdAndS3Key(bucket.getId(), key).stream()
                    .anyMatch(binding -> !binding.getConnection().getId().equals(mounted.getId()))) {
                throw new IOException("Archive key already belongs to another source connection");
            }
            var found = bundleFiles(job, endpoints, path);
            long originalBytes = found.stream().mapToLong(ScannedFileInfo::sizeBytes).sum();
            movement.setSizeBytes(originalBytes);

            FileMetadata link = catalog.entry(mounted, key);
            var occupied = exact(source, mounted, key);
            if (occupied.isPresent()) {
                boolean archived = occupied.get().entryType() == EntryType.SYMLINK
                        && matchesArchiveLink(link, bucket, key, occupied.get().symlinkTarget());
                if (purge && archived && !found.isEmpty() && allArchived(found, mounted, bucket, path, key)) {
                    // An earlier run recorded the archive but did not get to remove every original.
                    removeOriginals(job, endpoints, path, key);
                    return originalBytes;
                }
                // A crash can leave the empty file that a link was about to replace.
                boolean placeholder = link.getCompression() != null && occupied.get().entryType() == EntryType.FILE
                        && occupied.get().sizeBytes() == 0;
                if (!placeholder) {
                    throw new IOException(archived ? key + " already links to an archive. Recall or rename it first"
                            : key + " already exists on the source");
                }
            }
            if (found.isEmpty()) throw new IOException("No regular files found");

            Bundle bundle = pack(endpoints, format, path, found, originalBytes);
            PublishCommit commit = (object, checksum) -> commitBundle(job, endpoints, path, format, bundle, link, object, checksum);
            if (exact(endpoints.writer(), bucket, key).isPresent()) {
                adoptBundle(endpoints, format, key, bundle, commit);
            } else {
                publish(endpoints, key, bundle.length(), bundle.checksum(), job.getPlan().storageClass(), movement,
                        () -> packing(endpoints, format, path, found), () -> verifyBundle(endpoints, format, key, bundle), commit);
            }
            if (purge) removeOriginals(job, endpoints, path, key);
            return originalBytes;
        } catch (IOException | RuntimeException failure) {
            recordFailed(movement, failure);
            throw failure;
        }
    }

    private List<ScannedFileInfo> bundleFiles(TransferJob job, Endpoints endpoints, String path) throws IOException {
        if (!path.endsWith("/")) {
            return exact(endpoints.reader(), endpoints.source(), path).filter(file -> file.entryType() == EntryType.FILE)
                    .map(List::of).orElse(List.of());
        }
        var found = new ArrayList<ScannedFileInfo>();
        int[] links = {0};
        endpoints.reader().visitFolderFiles(endpoints.source(), path, file -> {
            if (!file.relativePath().startsWith(path)) return;
            if (file.entryType() == EntryType.SYMLINK) links[0]++;
            if (file.entryType() != EntryType.FILE) return;
            if (found.size() == MAX_BUNDLE_FILES) {
                throw new IllegalArgumentException("A compressed file can hold up to " + MAX_BUNDLE_FILES + " files. Select smaller folders");
            }
            StoragePaths.requireSafe(file.relativePath());
            found.add(file);
        });
        if (links[0] > 0) {
            log(job, JobEvent.Level.WARNING, path, links[0] + " links were left in place. Compressed files hold regular files only");
        }
        found.sort(Comparator.comparing(ScannedFileInfo::relativePath));
        return found;
    }

    private void log(TransferJob job, JobEvent.Level level, String path, String message) {
        jobs.log(job.getId(), Instant.now(), level, path, message);
    }

    /** The folder that holds {@code path}, with a trailing slash, or an empty string. */
    private static String parent(String path) {
        return path.substring(0, StoragePaths.trimTrailingSlashes(path).lastIndexOf('/') + 1);
    }

    private static BundleCodec.PackingStream packing(Endpoints endpoints, Compression format, String path, List<ScannedFileInfo> found)
            throws IOException {
        int base = parent(path).length();
        return new BundleCodec.PackingStream(format, found.stream().map(file -> new BundleCodec.Entry(
                file.relativePath().substring(base), file.relativePath(), file.sizeBytes(), file.lastModifiedAt())).toList(),
                entry -> endpoints.reader().openReadStream(endpoints.source(), entry.path()));
    }

    /** Packs once without storing the result: storage needs the exact length before the first byte. */
    private Bundle pack(Endpoints endpoints, Compression format, String path, List<ScannedFileInfo> found, long originalBytes)
            throws IOException {
        return compressing(() -> {
            MessageDigest digest = sha256();
            try (var packing = packing(endpoints, format, path, found); var stream = new DigestInputStream(packing, digest)) {
                long length = stream.transferTo(OutputStream.nullOutputStream());
                return new Bundle(found, packing.checksums(), length, encode(digest.digest()), originalBytes);
            }
        });
    }

    @FunctionalInterface
    private interface Compressing<T> { T run() throws IOException; }

    private <T> T compressing(Compressing<T> work) throws IOException {
        try {
            compressions.acquire();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while waiting to compress", interrupted);
        }
        try {
            return work.run();
        } finally {
            compressions.release();
        }
    }

    /** Unpacks the stored object and compares every file in it with the source's. Returns the object's own SHA-256. */
    private static String verifyBundle(Endpoints endpoints, Compression format, String key, Bundle bundle) throws IOException {
        MessageDigest digest = sha256();
        try (var stream = new DigestInputStream(endpoints.writer().openReadStream(endpoints.target(), key), digest)) {
            var missing = new HashMap<>(bundle.checksums());
            BundleCodec.unpack(format, stream, (name, content) -> {
                MessageDigest entry = sha256();
                new DigestInputStream(content, entry).transferTo(OutputStream.nullOutputStream());
                if (!encode(entry.digest()).equals(missing.remove(name))) {
                    throw new IOException("Compressed archive does not match the source: " + name);
                }
            });
            if (!missing.isEmpty()) throw new IOException("Compressed archive is missing " + missing.size() + " files");
            stream.transferTo(OutputStream.nullOutputStream());
        }
        return encode(digest.digest());
    }

    /** Uses an object that already holds exactly these files, such as one an interrupted job left. Never replaces another. */
    private static void adoptBundle(Endpoints endpoints, Compression format, String key, Bundle bundle, PublishCommit commit)
            throws IOException {
        String checksum;
        try {
            checksum = verifyBundle(endpoints, format, key, bundle);
        } catch (IOException different) {
            throw new IOException("The archive already has a different " + key + ". Rename the source or remove that object first", different);
        }
        ScannedFileInfo object = exact(endpoints.writer(), endpoints.target(), key)
                .orElseThrow(() -> new IOException("Archive object could not be found"));
        commit.run(object, checksum);
    }

    private void commitBundle(TransferJob job, Endpoints endpoints, String path, Compression format, Bundle bundle, FileMetadata link,
                              ScannedFileInfo object, String checksum) throws IOException {
        StorageConnection mounted = endpoints.source();
        StorageConnector source = endpoints.reader();
        String key = object.relativePath();
        var current = new ArrayList<ScannedFileInfo>(bundle.files().size());
        for (var file : bundle.files()) {
            var physical = exact(source, mounted, file.relativePath());
            if (physical.isEmpty() || !physical.get().samePhysical(file)) {
                throw new IOException("Source changed during archive: " + file.relativePath());
            }
            current.add(physical.get());
        }
        if (job.getArchiveMode() == ArchiveMode.COPY) {
            recordBundle(job, endpoints, path, format, bundle, current, object, checksum, null, null);
            return;
        }
        // Links can only replace a file, so an empty one holds the place.
        describeBundle(link, format, bundle);
        link.setStorageState(StorageState.ARCHIVING);
        FileMetadata saved = files.save(link);
        try {
            source.writeStream(mounted, key, InputStream.nullInputStream(), 0, null);
            source.replaceWithSymlink(mounted, key, StoragePaths.ARCHIVE_REFERENCE + saved.getId(), () -> {
                ScannedFileInfo stub = exact(source, mounted, key).filter(item -> item.entryType() == EntryType.SYMLINK)
                        .orElseThrow(() -> new IOException("Archive symbolic link was not created"));
                recordBundle(job, endpoints, path, format, bundle, current, object, checksum, saved,
                        new ScannedFileInfo(key, object.sizeBytes(), stub.lastModifiedAt(), null, EntryType.SYMLINK, stub.symlinkTarget()));
            });
        } catch (IOException | RuntimeException failure) {
            suppress(failure, () -> {
                if (exact(source, mounted, key).filter(item -> item.entryType() == EntryType.FILE && item.sizeBytes() == 0).isPresent()) {
                    source.deleteFile(mounted, key);
                }
                files.deleteById(saved.getId());
            });
            throw failure;
        }
    }

    private static void describeBundle(FileMetadata file, Compression format, Bundle bundle) {
        file.setCompression(format);
        file.setOriginalSizeBytes(bundle.originalBytes());
        file.setEntryCount(bundle.files().size());
        file.setErrorMessage(null);
    }

    /** Records the object, its link if there is one, and every original, which stays an archived copy until it is removed. */
    private void recordBundle(TransferJob job, Endpoints endpoints, String path, Compression format, Bundle bundle,
                              List<ScannedFileInfo> current, ScannedFileInfo object, String checksum, FileMetadata link, ScannedFileInfo stub) {
        StorageConnection mounted = endpoints.source();
        StorageConnection bucket = endpoints.target();
        String key = object.relativePath();
        int base = parent(path).length();
        transaction.executeWithoutResult(status -> {
            Instant now = Instant.now();
            var known = known(mounted, path);
            FileMetadata target = catalog.entry(bucket, key);
            CatalogScanService.updatePhysical(target, object);
            describeBundle(target, format, bundle);
            target.setStorageState(StorageState.ARCHIVED);
            target.setChecksumSha256(checksum);
            target.setS3Key(key);
            target.setS3StorageClass(object.storageClass());
            target.setArchivedAt(now);
            files.save(target);
            if (link != null) {
                CatalogScanService.updatePhysical(link, stub);
                link.setStorageState(StorageState.ARCHIVED_SYMLINK);
                bind(link, bucket, object, checksum, now);
                files.save(link);
            }
            var originals = new ArrayList<FileMetadata>(current.size());
            var records = new ArrayList<FileMovement>(current.size());
            for (var file : current) {
                String original = bundle.checksums().get(file.relativePath().substring(base));
                FileMetadata row = known.get(file.relativePath());
                if (row == null) row = CatalogScanService.newEntry(mounted, file.relativePath());
                CatalogScanService.updatePhysical(row, file);
                CatalogScanService.recordOwnRead(row, file);
                row.setStorageState(StorageState.ARCHIVED_COPY);
                row.setErrorMessage(null);
                row.setCompression(format);
                bind(row, bucket, object, original, now);
                originals.add(row);

                var movement = movement(job, endpoints, file.relativePath(), key, file.sizeBytes());
                movement.setCompression(format);
                movement.setSymlinkReference(stub == null ? null : stub.symlinkTarget());
                // The stored file was unpacked and matched against this checksum before the commit.
                movement.setSourceChecksum(original);
                movement.setTargetChecksum(original);
                movement.setOutcome(FileMovement.Outcome.VERIFIED);
                movement.setRecordedAt(now);
                records.add(movement);
            }
            files.saveAll(originals);
            movements.saveAll(records);
        });
    }

    private static void bind(FileMetadata file, StorageConnection bucket, ScannedFileInfo object, String checksum, Instant archivedAt) {
        file.setTargetConnection(bucket);
        file.setS3Key(object.relativePath());
        file.setS3StorageClass(object.storageClass());
        file.setChecksumSha256(checksum);
        file.setArchivedAt(archivedAt);
    }

    private Map<String, FileMetadata> known(StorageConnection connection, String path) {
        if (!path.endsWith("/")) {
            return files.findByConnectionIdAndRelativePath(connection.getId(), path).map(file -> Map.of(path, file)).orElse(Map.of());
        }
        // LIKE can ignore case, so check the folder again.
        return files.below(connection.getId(), JobService.prefixPattern(path)).stream()
                .filter(file -> file.getRelativePath().startsWith(path))
                .collect(Collectors.toMap(FileMetadata::getRelativePath, file -> file));
    }

    private static boolean inBundle(FileMetadata row, StorageConnection bucket, String key) {
        return row != null && row.getStorageState() == StorageState.ARCHIVED_COPY && key.equals(row.getS3Key())
                && row.getTargetConnection() != null && row.getTargetConnection().getId().equals(bucket.getId());
    }

    private static boolean unchanged(FileMetadata row, ScannedFileInfo physical) {
        return physical.entryType() == EntryType.FILE && physical.sizeBytes() == row.getSizeBytes()
                && Objects.equals(physical.lastModifiedAt(), row.getLastModifiedAt());
    }

    private boolean allArchived(List<ScannedFileInfo> found, StorageConnection mounted, StorageConnection bucket, String path, String key) {
        var known = known(mounted, path);
        return found.stream().allMatch(file -> inBundle(known.get(file.relativePath()), bucket, key)
                && unchanged(known.get(file.relativePath()), file));
    }

    /**
     * Removes originals that are safely archived, then the folders that leaves empty. Files that were added or changed
     * meanwhile stay. The archive is already complete, so anything left behind is a warning and not a failure.
     */
    private void removeOriginals(TransferJob job, Endpoints endpoints, String path, String key) {
        StorageConnection mounted = endpoints.source();
        StorageConnector source = endpoints.reader();
        for (var row : known(mounted, path).values()) {
            if (!inBundle(row, endpoints.target(), key)) continue;
            String original = row.getRelativePath();
            try {
                var physical = exact(source, mounted, original);
                if (physical.isPresent() && !unchanged(row, physical.get())) {
                    log(job, JobEvent.Level.WARNING, original, "Kept because it changed after it was archived in " + key);
                    continue;
                }
                if (physical.isPresent()) source.deleteFile(mounted, original);
                files.delete(row);
            } catch (IOException | RuntimeException failure) {
                log(job, JobEvent.Level.WARNING, original, "Archived in " + key + ", but the original could not be removed: "
                        + StorageErrors.describe(failure));
            }
        }
        if (path.endsWith("/")) removeEmptyFolders(job, endpoints, path);
    }

    private void removeEmptyFolders(TransferJob job, Endpoints endpoints, String path) {
        StorageConnection mounted = endpoints.source();
        String folder = StoragePaths.trimTrailingSlashes(path);
        try {
            var folders = new TreeSet<String>(Comparator.reverseOrder());
            folders.add(folder);
            endpoints.reader().visitFolderFiles(mounted, path, item -> {
                if (item.entryType() == EntryType.DIRECTORY && item.relativePath().startsWith(path)) folders.add(item.relativePath());
            });
            boolean kept = false;
            // Reverse order puts the contents of a folder before the folder.
            for (String empty : folders) {
                if (!endpoints.reader().deleteEmptyDirectory(mounted, empty)) kept = true;
                else files.findByConnectionIdAndRelativePath(mounted.getId(), empty).ifPresent(files::delete);
            }
            if (kept) log(job, JobEvent.Level.WARNING, path, "Some folders were kept because they still have content or the connector cannot remove folders");
        } catch (IOException | RuntimeException failure) {
            log(job, JobEvent.Level.WARNING, path, "Empty folders could not be removed: " + StorageErrors.describe(failure));
        }
    }

    /** Where the contents of the packed file at {@code key} go when it is recalled to {@code targetPath}. */
    static String extractionRoot(String key, String targetPath) {
        Compression format = Compression.ofPath(key);
        return parent(targetPath) + format.originalPath(key).substring(parent(key).length());
    }

    /**
     * Recalls a packed file, unpacks it beside itself and removes it. Returns false, having done nothing, when Koonj did
     * not pack the object. The archive copy is only removed after every file is in place.
     */
    private boolean recallAndExtract(TransferJob job, Endpoints endpoints, ScannedFileInfo found, String targetPath, FileMovement movement)
            throws IOException {
        StorageConnection bucket = endpoints.source();
        StorageConnection mounted = endpoints.target();
        StorageConnector source = endpoints.writer();
        String key = found.relativePath();
        Compression format = catalog.entry(bucket, key).getCompression();
        var contents = format == null ? List.<FileMovement>of()
                : movements.bundleContents(bucket.getId(), key, PageRequest.of(0, MAX_BUNDLE_FILES)).getContent();
        if (contents.isEmpty()) {
            log(job, JobEvent.Level.INFO, key, "Recalled without extracting because Koonj has no record of compressing it");
            return false;
        }
        movement.setCompression(format);
        String root = extractionRoot(key, targetPath);
        var footprint = reservations.footprint(job, bucket, mounted);
        String destination = parent(targetPath);
        int base = parent(key).length();
        String name = root.substring(destination.length());
        var expected = new HashMap<String, FileMovement>();
        for (var item : contents) {
            String entry = item.getSourcePath().substring(base);
            if (!entry.equals(name) && !entry.startsWith(name + "/")) throw new IOException("Unexpected file in the archive record: " + entry);
            StoragePaths.requireSafe(entry);
            requireFootprint(footprint, key, destination + entry);
            expected.put(entry, item);
            // Checked before anything is recalled, so that a conflict leaves the link as it was.
            present(source, mounted, destination + entry, item);
        }
        recall(endpoints, found, targetPath, false, movement, false);

        var missing = new HashMap<>(expected);
        try (var packed = source.openReadStream(mounted, targetPath)) {
            BundleCodec.unpack(format, packed, (entry, content) -> {
                var item = missing.remove(entry);
                if (item == null) throw new IOException("The compressed file has an unexpected entry: " + entry);
                if (present(source, mounted, destination + entry, item)) return;
                source.writeStream(mounted, destination + entry, verifying(content, item.getSourceChecksum()), item.getSizeBytes(), null);
            });
        }
        if (!missing.isEmpty()) throw new IOException("The compressed file is missing " + missing.size() + " files");

        var restored = new ArrayList<ScannedFileInfo>(expected.size());
        for (String entry : new TreeSet<>(expected.keySet())) {
            restored.add(exact(source, mounted, destination + entry)
                    .orElseThrow(() -> new IOException("Extracted file could not be found: " + entry)));
        }
        source.deleteFile(mounted, targetPath);
        boolean remove = job.isDeleteFromTarget();
        if (remove) endpoints.reader().deleteFile(bucket, key);
        transaction.executeWithoutResult(status -> {
            Instant now = Instant.now();
            var known = new HashMap<>(known(mounted, root));
            known.putAll(known(mounted, root + "/"));
            var rows = new ArrayList<FileMetadata>(restored.size());
            var records = new ArrayList<FileMovement>(restored.size());
            for (var file : restored) {
                var item = expected.get(file.relativePath().substring(destination.length()));
                FileMetadata row = known.get(file.relativePath());
                if (row == null) row = CatalogScanService.newEntry(mounted, file.relativePath());
                CatalogScanService.updatePhysical(row, file);
                CatalogScanService.recordAccess(row, file);
                CatalogScanService.clearCompression(row);
                row.setStorageState(StorageState.LOCAL_ONLY);
                row.setErrorMessage(null);
                row.setChecksumSha256(item.getSourceChecksum());
                row.setTargetConnection(null);
                row.setS3Key(null);
                row.setS3StorageClass(null);
                row.setArchivedAt(null);
                rows.add(row);

                var record = movement(job, endpoints, key, file.relativePath(), file.sizeBytes());
                record.setCompression(format);
                record.setArchiveRemoved(remove);
                record.setSourceChecksum(item.getSourceChecksum());
                record.setTargetChecksum(item.getSourceChecksum());
                record.setOutcome(FileMovement.Outcome.VERIFIED);
                record.setRecordedAt(now);
                records.add(record);
            }
            files.saveAll(rows);
            movements.saveAll(records);
            files.findByConnectionIdAndRelativePath(mounted.getId(), targetPath).ifPresent(files::delete);
            if (remove) {
                files.findByConnectionIdAndRelativePath(bucket.getId(), key).ifPresent(files::delete);
                catalog.clearArchiveCopiesForKey(bucket.getId(), key);
            }
        });
        return true;
    }

    /** Whether the file is already there with the same contents. Fails when something else is. */
    private static boolean present(StorageConnector connector, StorageConnection connection, String path, FileMovement expected)
            throws IOException {
        var existing = exact(connector, connection, path);
        if (existing.isEmpty()) return false;
        if (existing.get().entryType() != EntryType.FILE || existing.get().sizeBytes() != expected.getSizeBytes()
                || !checksum(connector, connection, path).equals(expected.getSourceChecksum())) {
            throw new IOException("Not extracted because a different " + path + " already exists");
        }
        return true;
    }

    private void recordArchive(FileMetadata local, StorageConnection bucket, ScannedFileInfo object,
                               ScannedFileInfo physicalSource, String checksum, ArchiveMode mode, FileMovement movement) {
        transaction.executeWithoutResult(status -> {
            Instant now = Instant.now();
            FileMetadata target = catalog.entry(bucket, object.relativePath());
            CatalogScanService.updatePhysical(target, object);
            target.setStorageState(StorageState.ARCHIVED);
            target.setChecksumSha256(checksum);
            target.setS3Key(object.relativePath());
            target.setS3StorageClass(object.storageClass());
            target.setArchivedAt(now);
            files.save(target);

            CatalogScanService.updatePhysical(local, physicalSource);
            CatalogScanService.recordOwnRead(local, physicalSource);
            local.setTargetConnection(bucket);
            local.setS3Key(object.relativePath());
            local.setS3StorageClass(object.storageClass());
            local.setChecksumSha256(checksum);
            local.setArchivedAt(now);
            local.setStorageState(mode == ArchiveMode.PURGE ? StorageState.ARCHIVED_SYMLINK : StorageState.ARCHIVED_COPY);
            files.save(local);
            recordVerified(movement, now);
        });
    }

    private void removeStaging(StorageConnector connector, StorageConnection connection, String key) {
        try {
            connector.deleteFile(connection, key);
        } catch (IOException | RuntimeException failure) {
            System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,
                    "Could not remove archive staging object", failure);
        }
    }

    private void recall(Endpoints endpoints, ScannedFileInfo found, String path, boolean deleteFromTarget, FileMovement movement,
                        boolean record) throws IOException {
        StorageConnection bucket = endpoints.source();
        StorageConnection mounted = endpoints.target();
        StorageConnector s3 = endpoints.reader();
        StorageConnector source = endpoints.writer();
        String key = found.relativePath();
        if (s3.capabilities().coldTiers() && (found.tier() == StorageTier.ARCHIVE
                || found.storageClass() != null && RESTORE_REQUIRED.contains(found.storageClass().toUpperCase(Locale.ROOT)))
                && s3.requestColdRestore(bucket, key).isPresent()) {
            throw new IOException("Restore from the archive tier in progress. Retry recall after the object is available");
        }
        FileMetadata local = catalog.entry(mounted, path);
        var existing = exact(source, mounted, path);
        if (existing.isPresent()) {
            ScannedFileInfo physical = existing.get();
            if (physical.entryType() == EntryType.DIRECTORY
                    || (physical.entryType() == EntryType.SYMLINK && !matchesArchiveLink(local, bucket, key, physical.symlinkTarget()))) {
                throw new IOException("Recall destination does not match the archive reference");
            }
            if (physical.entryType() == EntryType.FILE) CatalogScanService.updatePhysical(local, physical);
            if (physical.entryType() == EntryType.SYMLINK) movement.setSymlinkReference(physical.symlinkTarget());
            local.setStorageState(StorageState.RECALLING);
            local.setErrorMessage(null);
            files.save(local);
        } else if (local.getId() != null) {
            files.delete(local);
        }

        try {
            FileMetadata object = catalog.entry(bucket, key);
            String expected = local.getEntryType() == EntryType.SYMLINK && local.getChecksumSha256() != null
                    ? local.getChecksumSha256() : object.getChecksumSha256();
            String checksum = expected == null ? checksum(s3, bucket, key) : expected;
            try (InputStream stream = verifying(s3.openTransferStream(bucket, key, found.sizeBytes()), checksum, movement::setSourceChecksum)) {
                source.restore(mounted, path, stream, found.sizeBytes(), () -> {
                    ScannedFileInfo restored = exact(source, mounted, path)
                            .filter(item -> item.entryType() == EntryType.FILE)
                            .orElseThrow(() -> new IOException("Restored source file could not be found"));
                    movement.setTargetChecksum(checksum(source, mounted, path));
                    if (!checksum.equals(movement.getTargetChecksum()) || !checksum.equals(movement.getSourceChecksum())) {
                        throw new IOException("Restored file SHA-256 checksum mismatch");
                    }
                    if (deleteFromTarget) s3.deleteFile(bucket, key);
                    try {
                        transaction.executeWithoutResult(status -> {
                            FileMetadata file = catalog.entry(mounted, path);
                            CatalogScanService.updatePhysical(file, restored);
                            CatalogScanService.recordAccess(file, restored);
                            file.setStorageState(StorageState.LOCAL_ONLY);
                            file.setErrorMessage(null);
                            file.setChecksumSha256(checksum);
                            file.setTargetConnection(deleteFromTarget ? null : bucket);
                            file.setS3Key(deleteFromTarget ? null : key);
                            file.setS3StorageClass(deleteFromTarget ? null : found.storageClass());
                            CatalogScanService.clearCompression(file);
                            files.save(file);

                            if (deleteFromTarget) {
                                if (object.getId() != null) files.delete(object);
                                catalog.clearArchiveCopiesForKey(bucket.getId(), key);
                            } else {
                                CatalogScanService.updatePhysical(object, found);
                                object.setStorageState(StorageState.ARCHIVED);
                                object.setChecksumSha256(checksum);
                                object.setS3Key(key);
                                object.setS3StorageClass(found.storageClass());
                                files.save(object);
                            }
                            movement.setArchiveRemoved(deleteFromTarget);
                            if (record) recordVerified(movement, Instant.now());
                        });
                    } catch (RuntimeException failure) {
                        if (deleteFromTarget) suppress(failure, () -> {
                            try (InputStream restoredBytes = source.openReadStream(mounted, path)) {
                                s3.writeStream(bucket, key, restoredBytes, restored.sizeBytes(), found.storageClass());
                            }
                        });
                        throw failure;
                    }
                });
            }
        } catch (IOException | RuntimeException failure) {
            markFailed(source, mounted, path, failure);
            throw failure;
        }
    }

    private void markFailed(StorageConnector connector, StorageConnection connection, String path, Exception failure) {
        suppress(failure, () -> {
            var physical = exact(connector, connection, path);
            var current = files.findByConnectionIdAndRelativePath(connection.getId(), path);
            if (physical.isEmpty()) {
                current.ifPresent(files::delete);
                return;
            }
            FileMetadata file = current.orElseGet(() -> catalog.entry(connection, path));
            if (file.getEntryType() != EntryType.SYMLINK
                    || !Objects.equals(file.getSymlinkTarget(), physical.get().symlinkTarget())) {
                CatalogScanService.updatePhysical(file, physical.get());
                CatalogScanService.recordOwnRead(file, physical.get());
            }
            file.setStorageState(StorageState.FAILED);
            file.setErrorMessage(StorageErrors.describe(failure));
            files.save(file);
        });
    }

    private static void suppress(Exception failure, StorageConnector.RestoreCommit cleanup) {
        try {
            cleanup.run();
        } catch (IOException | RuntimeException error) {
            failure.addSuppressed(error);
        }
    }

    private static Optional<ScannedFileInfo> exact(StorageConnector connector, StorageConnection connection, String path)
            throws IOException {
        return connector.statFile(connection, path);
    }

    private static String s3Uri(StorageConnection bucket, String key) {
        return "s3://" + bucket.getBasePathOrBucket() + "/" + StoragePaths.objectKey(bucket, key);
    }

    private static String checksum(StorageConnector connector, StorageConnection connection, String path) throws IOException {
        MessageDigest digest = sha256();
        try (var stream = new DigestInputStream(connector.openReadStream(connection, path), digest)) {
            stream.transferTo(OutputStream.nullOutputStream());
        }
        return encode(digest.digest());
    }

    private static InputStream verifying(InputStream input, String expected) {
        return verifying(input, expected, ignored -> {});
    }

    private static InputStream verifying(InputStream input, String expected, Consumer<String> observed) {
        var stream = new DigestInputStream(input, sha256());
        return new FilterInputStream(stream) {
            private boolean verified;

            private int check(int count) throws IOException {
                if (count == -1 && !verified) {
                    String actual = encode(stream.getMessageDigest().digest());
                    observed.accept(actual);
                    if (!expected.equals(actual)) throw new IOException("SHA-256 checksum mismatch");
                    verified = true;
                }
                return count;
            }

            @Override
            public int read() throws IOException { return check(super.read()); }

            @Override
            public int read(byte[] bytes, int offset, int length) throws IOException {
                return check(super.read(bytes, offset, length));
            }
        };
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static String encode(byte[] digest) { return HexFormat.of().formatHex(digest); }

    private record Endpoints(StorageConnection source, StorageConnector reader,
                             StorageConnection target, StorageConnector writer) {
        Endpoints throttled(TransferJob job, TransferThrottle throttle) {
            return TransferThrottle.applies(job) ? new Endpoints(source, new ThrottledConnector(reader, throttle),
                    target, new ThrottledConnector(writer, throttle)) : this;
        }
    }
}
