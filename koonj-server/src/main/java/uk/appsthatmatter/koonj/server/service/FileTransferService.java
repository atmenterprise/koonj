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
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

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

    public FileTransferService(ConnectionService connections, StorageConnectors connectors,
                               FileMetadataRepository files, FileMovementRepository movements, CatalogScanService catalog, JobService jobs,
                               TransactionTemplate transaction, TransferReservations reservations,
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
        this.maxParallelFiles = Math.clamp(maxParallelFiles, 1, 64);
        this.inFlightBytes = Math.clamp(inFlightMiB, 16, 65536) * 1024L * 1024;
    }

    public JobResponse submit(Operation operation, TransferRequest request) {
        Endpoints endpoints = endpoints(operation, request.sourceConnectionId(), request.targetConnectionId());
        boolean archive = operation == Operation.ARCHIVE;
        String storageClass = storageClass(request.storageClass(), archive, endpoints);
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
        Set<String> requestedPaths = new LinkedHashSet<>();
        java.util.stream.Stream.concat(paths.stream(), targetFolders.stream())
                .map(path -> path.isEmpty() ? "/" : path).forEach(requestedPaths::add);
        var plan = new TransferPlan(storageClass, List.copyOf(paths), List.copyOf(targetFolders), restorePaths, exactPaths, null, null);
        TransferJob job = jobs.create(operation, request.sourceConnectionId(), request.targetConnectionId(),
                List.copyOf(requestedPaths), request.archiveMode(), request.deleteFromTarget(), JobService.BACKGROUND, plan, null);
        JobResponse accepted = JobResponse.from(job);
        execute(job);
        return accepted;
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
        Endpoints endpoints = endpoints(job.getOperation(), job.getSourceConnectionId(), job.getTargetConnectionId());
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
        try (var batch = new TransferBatch(jobs, job, maxParallelFiles, inFlightBytes, handled, count.files(), count.bytes())) {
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
            try {
                endpoints.reader().visitFolderFiles(endpoints.source(), folder, file -> {
                    jobs.checkpoint(job);
                    String key = file.relativePath();
                    if (file.entryType() != EntryType.FILE || !key.startsWith(folder)) return;
                    matched[0] = true;
                    if (!selectedFiles.containsKey(key)) enqueue.accept(file);
                });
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
        var movement = new FileMovement();
        movement.setJobId(job.getId());
        boolean archive = job.getOperation() == Operation.ARCHIVE;
        movement.setOperation(archive
                ? job.getArchiveMode() == ArchiveMode.PURGE ? FileMovement.Operation.ARCHIVE_PURGE : FileMovement.Operation.ARCHIVE_COPY
                : FileMovement.Operation.RECALL);
        movement.setSourceConnectionId(endpoints.source().getId());
        movement.setSourceLocation(endpoints.source().getName());
        movement.setSourcePath(found.relativePath());
        movement.setTargetConnectionId(endpoints.target().getId());
        movement.setTargetLocation(endpoints.target().getName());
        movement.setTargetPath(targetPath);
        movement.setSizeBytes(found.sizeBytes());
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
            else recall(endpoints, found, targetPath, job.isDeleteFromTarget(), movement);
            return found.sizeBytes();
        } catch (IOException | RuntimeException failure) {
            // A rolled-back verification may have obtained an ID before the transaction failed.
            movement.setId(null);
            movement.setArchiveRemoved(false);
            movement.setError(StorageErrors.describe(failure));
            movement.setOutcome(FileMovement.Outcome.FAILED);
            movement.setRecordedAt(Instant.now());
            movements.save(movement);
            throw failure;
        }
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

        String staging = StoragePaths.ARCHIVE_STAGING_PREFIX + UUID.randomUUID();
        String backup = staging + "-previous";
        Optional<ScannedFileInfo> previous = Optional.empty();
        boolean publishAttempted = false;
        boolean preserveBackup = false;
        String backupChecksum = null;
        try {
            previous = exact(s3, bucket, path);
            if (previous.isPresent()) {
                ScannedFileInfo prior = previous.get();
                MessageDigest digest = sha256();
                try (var stream = new DigestInputStream(s3.openReadStream(bucket, path), digest)) {
                    s3.writeStream(bucket, backup, stream, prior.sizeBytes(), null);
                }
                backupChecksum = encode(digest.digest());
                FileMetadata known = catalog.entry(bucket, path);
                boolean knownVersion = prior.sizeBytes() == known.getSizeBytes()
                        && Objects.equals(prior.lastModifiedAt(), known.getLastModifiedAt());
                if ((knownVersion && known.getChecksumSha256() != null && !backupChecksum.equals(known.getChecksumSha256()))
                        || !backupChecksum.equals(checksum(s3, bucket, backup))) {
                    throw new IOException("Existing archive backup checksum mismatch");
                }
            }

            var tracked = Checksums.track(source.openReadStream(mounted, path), PROVIDER_ALGORITHMS);
            try (var stream = tracked) {
                s3.writeStream(bucket, staging, stream, found.sizeBytes(), null);
            }
            String checksum = tracked.checksums().stream()
                    .filter(item -> item.algorithm().equals(ProviderChecksum.SHA256)).findFirst().orElseThrow().value();
            movement.setSourceChecksum(checksum);
            if (!checksum.equals(checksum(s3, bucket, staging))) throw new IOException("Archive checksum mismatch");

            publishAttempted = true;
            try (InputStream verified = verifying(s3.openReadStream(bucket, staging), checksum)) {
                s3.writeStream(bucket, path, verified, found.sizeBytes(), storageClass);
            }
            movement.setTargetChecksum(checksum(s3, bucket, path));
            if (!checksum.equals(movement.getTargetChecksum())) throw new IOException("Published archive checksum mismatch");
            // Koonj's SHA-256 is the source of truth; where the provider keeps its own checksums, they must agree.
            var mismatched = Checksums.mismatches(tracked.checksums(), s3.providerChecksums(bucket, path));
            if (!mismatched.isEmpty()) {
                throw new IOException("Storage provider " + String.join(", ", mismatched) + " checksum mismatch");
            }
            ScannedFileInfo object = exact(s3, bucket, path)
                    .orElseThrow(() -> new IOException("Uploaded archive object could not be found"));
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
        } catch (IOException | RuntimeException failure) {
            if (publishAttempted) {
                if (previous.isEmpty()) suppress(failure, () -> s3.deleteFile(bucket, path));
                else {
                    ScannedFileInfo prior = previous.get();
                    try (InputStream stream = verifying(s3.openReadStream(bucket, backup), backupChecksum)) {
                        s3.writeStream(bucket, path, stream, prior.sizeBytes(), prior.storageClass());
                    } catch (IOException | RuntimeException rollback) {
                        preserveBackup = true;
                        failure.addSuppressed(rollback);
                        System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,
                                "Could not restore previous archive. Backup retained at " + backup, rollback);
                    }
                }
            }
            markFailed(source, mounted, path, failure);
            throw failure;
        } finally {
            removeStaging(s3, bucket, staging);
            if (previous.isPresent() && !preserveBackup) removeStaging(s3, bucket, backup);
        }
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

    private void recall(Endpoints endpoints, ScannedFileInfo found, String path, boolean deleteFromTarget, FileMovement movement)
            throws IOException {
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
                            recordVerified(movement, Instant.now());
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

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static String encode(byte[] digest) { return HexFormat.of().formatHex(digest); }

    private record Endpoints(StorageConnection source, StorageConnector reader,
                             StorageConnection target, StorageConnector writer) {}
}
