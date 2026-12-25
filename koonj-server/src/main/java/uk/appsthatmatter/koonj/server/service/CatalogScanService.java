package uk.appsthatmatter.koonj.server.service;

import uk.appsthatmatter.koonj.server.connectorruntime.StorageConnectors;
import uk.appsthatmatter.koonj.server.security.ProjectScope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import uk.appsthatmatter.koonj.server.connector.*;
import uk.appsthatmatter.koonj.server.dto.*;
import uk.appsthatmatter.koonj.server.entity.*;
import uk.appsthatmatter.koonj.server.repository.FileMetadataRepository;
import uk.appsthatmatter.koonj.server.repository.StorageConnectionRepository;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;

@Service
public class CatalogScanService {
    private static final Logger LOG = LoggerFactory.getLogger(CatalogScanService.class);
    private final ConnectionService connections;
    private final StorageConnectors connectors;
    private final FileMetadataRepository files;
    private final JobService jobs;
    private final TransactionTemplate transaction;
    private final StorageConnectionRepository storage;
    private final TransferReservations reservations;
    private final ConnectionHealthService health;
    /** The least time between two automatic scans of a source, so an unstable mount is not scanned over and over. */
    private static final Duration AUTOMATIC_INTERVAL = Duration.ofHours(1);

    public CatalogScanService(ConnectionService connections, StorageConnectors connectors,
                              FileMetadataRepository files, JobService jobs, TransactionTemplate transaction,
                              StorageConnectionRepository storage, TransferReservations reservations,
                              ConnectionHealthService health) {
        this.connections = connections;
        this.connectors = connectors;
        this.files = files;
        this.jobs = jobs;
        this.transaction = transaction;
        this.storage = storage;
        this.reservations = reservations;
        this.health = health;
    }

    public JobResponse submit(UUID id) { return submit(id, false); }

    /** Queues a scan. {@code acceptEmpty} confirms that the storage may be empty, which clears its catalog. */
    public JobResponse submit(UUID id, boolean acceptEmpty) {
        StorageConnection checked = connections.active(id);
        if (health.checkable(checked)) {
            var probe = health.check(List.of(checked)).get(id);
            if (!probe.healthy()) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, checked.getName() + " is not reachable. " + probe.message());
            }
            if (probe.empty() && !acceptEmpty) throw new ResponseStatusException(HttpStatus.CONFLICT, probe.message());
        }
        TransferJob job = transaction.execute(status -> {
            StorageConnection connection = storage.findByIdForUpdate(id, ProjectScope.id()).orElseThrow(() ->
                    new ResponseStatusException(HttpStatus.NOT_FOUND, "Storage connection was not found"));
            if (!connection.isActive()) throw new IllegalArgumentException("Storage connection is inactive");
            if (jobs.hasActiveScan(id)) throw new ResponseStatusException(HttpStatus.CONFLICT, "A scan already exists for this connection");
            return jobs.createScan(id, false, acceptEmpty);
        });
        JobResponse accepted = JobResponse.from(job);
        execute(job);
        return accepted;
    }

    public ScanSourcesResponse submitSources() {
        var queued = new ArrayList<TransferJob>();
        int existingScanCount = 0;
        int unavailableCount = 0;
        var sources = storage.activeSourceIds(ProjectScope.id());
        var probes = health.check(storage.findAllById(sources).stream().filter(health::checkable).toList());
        for (UUID id : sources) {
            if (probes.containsKey(id) && !probes.get(id).usable()) {
                unavailableCount++;
                continue;
            }
            try {
                TransferJob job = transaction.execute(status -> {
                    StorageConnection connection = storage.findByIdForUpdate(id, ProjectScope.id()).orElse(null);
                    if (connection == null || !connection.isActive() || connection.getRole() == StorageRole.TARGET) return null;
                    if (jobs.hasActiveScan(id)) throw new ResponseStatusException(HttpStatus.CONFLICT, "A scan already exists");
                    return jobs.createScan(id, false, false);
                });
                if (job != null) {
                    queued.add(job);
                    execute(job);
                }
            } catch (ResponseStatusException conflict) {
                if (!HttpStatus.CONFLICT.equals(conflict.getStatusCode())) throw conflict;
                existingScanCount++;
            }
        }
        return new ScanSourcesResponse(queued.stream().map(JobResponse::from).toList(), existingScanCount, unavailableCount);
    }

    /** Queues an automatic scan unless the source is busy or had one recently. */
    void submitAutomatic(UUID id) {
        try {
            TransferJob job = transaction.execute(status -> {
                StorageConnection connection = storage.findByIdForUpdate(id, ProjectScope.id()).orElse(null);
                if (connection == null || !connection.isActive() || jobs.hasActiveScan(id)
                        || jobs.scannedAutomaticallySince(id, Instant.now().minus(AUTOMATIC_INTERVAL))) return null;
                return jobs.createScan(id, true, false);
            });
            if (job != null) execute(job);
        } catch (ResponseStatusException busy) {
            // A transfer is using the storage, or it went away again. The next check tries again.
            LOG.debug("Automatic scan of connection {} was not queued: {}", id, busy.getReason());
        }
    }

    /** Queues a scan for a policy. The caller executes it once its own transaction has committed. */
    TransferJob createForPolicy(UUID id, JobService.PolicyOrigin origin) {
        return transaction.execute(status -> {
            StorageConnection connection = storage.findByIdForUpdate(id, ProjectScope.id()).orElseThrow(() ->
                    new ResponseStatusException(HttpStatus.NOT_FOUND, "Storage connection was not found"));
            if (!connection.isActive()) throw new IllegalArgumentException("Storage connection is inactive");
            if (jobs.hasActiveScan(id)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Another scan of the source is running");
            return jobs.createForPolicy(origin, TransferJob.Operation.SCAN, id, null, List.of(), ArchiveMode.COPY, null);
        });
    }

    public void execute(TransferJob job) {
        if (!jobs.distributed()) jobs.execute(job, this::scan);
    }

    void scan(TransferJob job) throws java.io.IOException {
        StorageConnection source = connections.active(job.getSourceConnectionId());
        reservations.verifyScan(job, source);
        StorageConnector connector = connectors.resolve(source);
        List<ScannedFileInfo> discovered = connector.listFiles(source, "");
        jobs.checkpoint(job);
        if (discovered.isEmpty() && !job.isAcceptEmpty() && health.cataloged(source.getId())) {
            health.markEmpty(source.getId());
            throw new IOException(ConnectionHealthService.EMPTY);
        }
        jobs.totals(job, discovered.size(), discovered.stream().mapToLong(ScannedFileInfo::sizeBytes).sum());
        transaction.executeWithoutResult(status -> {
            var stale = new HashMap<String, FileMetadata>();
            var objects = new HashSet<String>();
            files.findByConnectionId(source.getId()).forEach(file -> stale.put(file.getRelativePath(), file));
            for (ScannedFileInfo found : discovered) {
                jobs.checkpoint(job);
                FileMetadata file = stale.remove(found.relativePath());
                if (file == null) file = newEntry(source, found.relativePath());
                if (file.getId() != null && found.entryType() == EntryType.SYMLINK
                        && (StoragePaths.ARCHIVE_REFERENCE + file.getId()).equals(found.symlinkTarget())
                        && file.getTargetConnection() != null && file.getS3Key() != null) {
                    file.setEntryType(EntryType.SYMLINK);
                    file.setSymlinkTarget(found.symlinkTarget());
                    if (file.getStorageState() != StorageState.FAILED) file.setStorageState(StorageState.ARCHIVED_SYMLINK);
                    files.save(file);
                    continue;
                }
                boolean changed = forgetChanged(file, found);
                if (connector.archiveTarget()) {
                    if (found.entryType() == EntryType.FILE) objects.add(found.relativePath());
                    file.setStorageState(StorageState.ARCHIVED);
                    file.setS3Key(found.relativePath());
                    file.setS3StorageClass(found.storageClass());
                } else if (found.symlinkTarget() != null && found.symlinkTarget().startsWith("s3://")) {
                    if (changed || file.getStorageState() != StorageState.FAILED) {
                        file.setStorageState(StorageState.ARCHIVED_SYMLINK);
                    }
                } else if (changed || file.getStorageState() == StorageState.PURGED_LOCAL) {
                    file.setStorageState(StorageState.LOCAL_ONLY);
                } else if (file.getStorageState() == StorageState.ARCHIVED) {
                    file.setStorageState(StorageState.ARCHIVED_COPY);
                }
                updatePhysical(file, found);
                recordAccess(file, found);
                files.save(file);
            }
            jobs.checkpoint(job);
            files.deleteAll(stale.values());
            health.clearEmpty(source.getId());
            if (connector.archiveTarget()) clearMissingArchiveCopies(source.getId(), key -> !objects.contains(key));
        });
        jobs.scanned(job, discovered.size(), Math.toIntExact(discovered.stream().filter(item -> item.entryType() == EntryType.FILE).count()));
    }

    /** Clears what Koonj knew about a file's content and archive copy when the file has changed. */
    private static boolean forgetChanged(FileMetadata file, ScannedFileInfo found) {
        boolean changed = file.getEntryType() != found.entryType() || file.getSizeBytes() != found.sizeBytes()
                || !Objects.equals(file.getLastModifiedAt(), found.lastModifiedAt())
                || !Objects.equals(file.getSymlinkTarget(), found.symlinkTarget());
        if (changed) {
            file.setChecksumSha256(null);
            file.setErrorMessage(null);
            if (found.entryType() != EntryType.SYMLINK
                    || !Objects.equals(file.getSymlinkTarget(), found.symlinkTarget())) {
                file.setArchivedAt(null);
                file.setTargetConnection(null);
                file.setS3Key(null);
                file.setS3StorageClass(null);
                clearCompression(file);
            }
        }
        return changed;
    }

    /** Updates one regular file of a mounted source, as a scan would. Returns whether its times were out of date. */
    boolean refresh(FileMetadata file, ScannedFileInfo found) {
        Instant accessed = file.getLastAccessedAt();
        boolean changed = forgetChanged(file, found);
        if (changed) file.setStorageState(StorageState.LOCAL_ONLY);
        updatePhysical(file, found);
        recordAccess(file, found);
        files.save(file);
        return changed || !Objects.equals(accessed, file.getLastAccessedAt());
    }

    void clearMissingArchiveCopies(UUID bucketId, Predicate<String> missing) {
        var states = List.of(StorageState.ARCHIVED_COPY, StorageState.ARCHIVED);
        files.findByTargetConnectionIdAndStorageStateIn(bucketId, states).stream()
                .filter(copy -> missing.test(copy.getS3Key()))
                .forEach(this::clearArchiveCopy);
    }

    void clearArchiveCopiesForKey(UUID bucketId, String key) {
        files.findByTargetConnectionIdAndS3Key(bucketId, key).forEach(this::clearArchiveCopy);
    }

    private void clearArchiveCopy(FileMetadata copy) {
        if (copy.getEntryType() == EntryType.FILE
                && (copy.getStorageState() == StorageState.ARCHIVED_COPY || copy.getStorageState() == StorageState.ARCHIVED)) {
            copy.setStorageState(StorageState.LOCAL_ONLY);
            copy.setTargetConnection(null);
            copy.setS3Key(null);
            copy.setS3StorageClass(null);
            clearCompression(copy);
            files.save(copy);
        }
    }

    static void clearCompression(FileMetadata file) {
        file.setCompression(null);
        file.setOriginalSizeBytes(null);
        file.setEntryCount(null);
    }

    FileMetadata entry(StorageConnection connection, String path) {
        return files.findByConnectionIdAndRelativePath(connection.getId(), path)
                .orElseGet(() -> newEntry(connection, path));
    }

    static FileMetadata newEntry(StorageConnection connection, String path) {
        FileMetadata file = new FileMetadata();
        file.setConnection(connection);
        file.setRelativePath(path);
        String name = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        file.setFileName(name.substring(name.lastIndexOf('/') + 1));
        return file;
    }

    static void updatePhysical(FileMetadata file, ScannedFileInfo found) {
        file.setEntryType(found.entryType());
        file.setSymlinkTarget(found.symlinkTarget());
        file.setSizeBytes(found.sizeBytes());
        file.setLastModifiedAt(found.lastModifiedAt());
        file.setExtension(found.entryType() == EntryType.FILE ? FileCategory.extensionOf(file.getFileName()) : null);
    }

    /** Records when the file was last read, unless the time only shows that Koonj read it. */
    static void recordAccess(FileMetadata file, ScannedFileInfo found) {
        Instant accessed = found.entryType() == EntryType.FILE ? found.lastAccessedAt() : null;
        if (accessed != null && accessed.equals(file.getKoonjAccessedAt())) return;
        file.setLastAccessedAt(accessed);
        file.setKoonjAccessedAt(null);
    }

    /** Remembers the access time left by a read of Koonj's own, such as an archive. {@code after} is the file once read. */
    static void recordOwnRead(FileMetadata file, ScannedFileInfo after) {
        if (after.entryType() != EntryType.FILE || Objects.equals(after.lastAccessedAt(), file.getLastAccessedAt())) return;
        file.setKoonjAccessedAt(after.lastAccessedAt());
    }

    public FileResponse get(UUID id) {
        return files.findByIdAndConnectionProjectId(id, ProjectScope.id()).map(FileResponse::from).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Catalog entry was not found"));
    }

    public FileAttributes attributes(UUID id) {
        FileResponse file = get(id);
        if (file.entryType() != EntryType.FILE) return FileAttributes.EMPTY;
        StorageConnection source = connections.get(file.connectionId());
        if (!source.isActive()) return FileAttributes.EMPTY;
        try {
            return connectors.resolve(source).fileAttributes(source, file.relativePath());
        } catch (IOException failure) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "File attributes could not be read from storage", failure);
        }
    }

    public PageResponse<FileResponse> list(UUID connectionId, StorageState state, String prefix, Pageable pageable) {
        return list(connectionId, state, prefix, null, null, pageable);
    }

    public PageResponse<FileResponse> list(UUID connectionId, StorageState state, String prefix,
                                           Instant activeAfter, Instant activeThrough, Pageable pageable) {
        UUID projectId = ProjectScope.id();
        Specification<FileMetadata> filter = (root, query, cb) ->
                cb.and(cb.equal(root.get("connection").get("projectId"), projectId),
                        cb.notEqual(root.get("storageState"), StorageState.PURGED_LOCAL));
        if (connectionId != null) {
            filter = filter.and((root, query, cb) -> cb.equal(root.get("connection").get("id"), connectionId));
        }
        if (state != null) filter = filter.and((root, query, cb) -> cb.equal(root.get("storageState"), state));
        if (prefix != null) {
            String normalized = StoragePaths.selection(prefix);
            if (!normalized.isEmpty() && prefix.endsWith("/")) normalized += "/";
            String value = StoragePaths.startingWith(normalized);
            filter = filter.and((root, query, cb) -> cb.like(root.get("relativePath"), value, '!'));
        }
        if (activeAfter != null) filter = filter.and(FileActivity.ACTIVITY.after(activeAfter));
        if (activeThrough != null) filter = filter.and(FileActivity.ACTIVITY.through(activeThrough));
        return PageResponse.from(files.findAll(filter, pageable).map(FileResponse::from));
    }
}
