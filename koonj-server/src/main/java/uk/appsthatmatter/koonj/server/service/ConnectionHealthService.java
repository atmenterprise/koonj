package uk.appsthatmatter.koonj.server.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import uk.appsthatmatter.koonj.server.connectorruntime.StorageConnectors;
import uk.appsthatmatter.koonj.server.dto.ConnectionHealth;
import uk.appsthatmatter.koonj.server.dto.ConnectionHealthStatus;
import uk.appsthatmatter.koonj.server.dto.ConnectionHealthStatus.State;
import uk.appsthatmatter.koonj.server.entity.ConnectionHealthRecord;
import uk.appsthatmatter.koonj.server.entity.StorageConnection;
import uk.appsthatmatter.koonj.server.entity.StorageState;
import uk.appsthatmatter.koonj.server.repository.ConnectionHealthRepository;
import uk.appsthatmatter.koonj.server.repository.FileMetadataRepository;
import uk.appsthatmatter.koonj.server.repository.StorageConnectionRepository;
import uk.appsthatmatter.koonj.server.repository.TransferJobRepository;
import uk.appsthatmatter.koonj.server.security.ProjectScope;
import uk.appsthatmatter.storage.connector.api.descriptor.StorageKind;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Checks storage connections and remembers the outcome, so outages are known before anyone uses the storage. */
@Service
public class ConnectionHealthService {
    static final String EMPTY = "The storage is empty but the catalog has entries for it. The catalog was kept. "
            + "Check that the storage is mounted, or confirm that it is empty to clear its catalog.";
    private final ConnectionService connections;
    private final StorageConnectors connectors;
    private final StorageConnectionRepository storage;
    private final ConnectionHealthRepository records;
    private final FileMetadataRepository files;
    private final TransferJobRepository jobs;
    private final TransferReservations reservations;
    private final JobService jobService;
    private final TransactionTemplate transaction;
    private final Duration timeout;
    private final Map<ProbeKey, CompletableFuture<Probe>> running = new ConcurrentHashMap<>();

    ConnectionHealthService(ConnectionService connections, StorageConnectors connectors, StorageConnectionRepository storage,
                            ConnectionHealthRepository records, FileMetadataRepository files, TransferJobRepository jobs,
                            TransferReservations reservations, JobService jobService, TransactionTemplate transaction,
                            @Value("${koonj.connections.check-timeout:20s}") Duration timeout) {
        this.connections = connections;
        this.connectors = connectors;
        this.storage = storage;
        this.records = records;
        this.files = files;
        this.jobs = jobs;
        this.reservations = reservations;
        this.jobService = jobService;
        this.transaction = transaction;
        this.timeout = timeout;
    }

    /** A connection as configured at one time, so an edited connection does not wait for a probe of its old settings. */
    private record ProbeKey(UUID connection, Instant updatedAt) {}

    record Probe(boolean healthy, String message, boolean empty) {
        boolean usable() { return healthy && !empty; }
    }

    /** Whether this server can judge the connection. Mounts routed to another worker pool may exist only there. */
    boolean checkable(StorageConnection connection) {
        return !jobService.distributed() || !mounted(connection)
                || reservations.inDefaultPool(connection.getBasePathOrBucket());
    }

    /** Checks the connections at the same time and records the results. */
    Map<UUID, Probe> check(Collection<StorageConnection> targets) {
        long deadline = System.nanoTime() + timeout.toNanos();
        var probes = targets.stream().collect(Collectors.toMap(Function.identity(), this::start));
        return probes.entrySet().stream().collect(Collectors.toMap(entry -> entry.getKey().getId(), entry -> {
            var result = await(entry.getValue(), deadline - System.nanoTime());
            record(entry.getKey(), result);
            return result;
        }));
    }

    private CompletableFuture<Probe> start(StorageConnection connection) {
        var key = new ProbeKey(connection.getId(), connection.getUpdatedAt());
        var created = new CompletableFuture<Probe>();
        var existing = running.putIfAbsent(key, created);
        if (existing != null) return existing;
        // A read from a dead network mount can block its thread for good, so it must not hold a pooled or carrier thread.
        Thread.ofPlatform().daemon().name("koonj-connection-check").start(() -> {
            try {
                created.complete(ProjectScope.call(connection.getProjectId(), () -> probe(connection)));
            } catch (Throwable failure) {
                created.completeExceptionally(failure);
            } finally {
                running.remove(key, created);
            }
        });
        return created;
    }

    private Probe await(CompletableFuture<Probe> probe, long nanos) {
        try {
            return probe.get(Math.max(0, nanos), TimeUnit.NANOSECONDS);
        } catch (TimeoutException slow) {
            return new Probe(false, "The storage did not respond within " + timeout.toSeconds() + " seconds", false);
        } catch (ExecutionException failure) {
            return new Probe(false, failure.getCause() instanceof Exception cause ? StorageErrors.describe(cause)
                    : "The storage could not be checked", false);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("The connection check was interrupted", interrupted);
        }
    }

    private Probe probe(StorageConnection connection) {
        ConnectionHealth health = connections.connectivity(connection.getId());
        if (!health.healthy()) return new Probe(false, health.message(), false);
        // A dropped mount often leaves its empty mount point behind, which still lists. Object stores report an error
        // instead, and listing them can be slow, so those are left to the check every scan makes.
        try {
            boolean empty = mounted(connection) && cataloged(connection.getId()) && !hasContent(connection);
            return new Probe(true, empty ? EMPTY : health.message(), empty);
        } catch (IOException failure) {
            return new Probe(false, StorageErrors.describe(failure), false);
        }
    }

    boolean cataloged(UUID connectionId) {
        return files.existsByConnectionIdAndStorageStateNot(connectionId, StorageState.PURGED_LOCAL);
    }

    private boolean mounted(StorageConnection connection) {
        try {
            return connectors.resolve(connection).capabilities().kind() == StorageKind.MOUNTED;
        } catch (IOException notInstalled) {
            return false;
        }
    }

    private static final class Found extends RuntimeException {
        Found() { super(null, null, false, false); }
    }

    private boolean hasContent(StorageConnection connection) throws IOException {
        var found = new boolean[1];
        try {
            connectors.resolve(connection).visitFiles(connection, "", item -> {
                found[0] = true;
                throw new Found();
            });
        } catch (IOException | RuntimeException stopped) {
            if (!found[0]) throw stopped;
        }
        return found[0];
    }

    private void record(StorageConnection connection, Probe probe) {
        change(connection.getId(), row -> {
            Instant now = Instant.now();
            boolean back = probe.usable() && (row.getOfflineSince() != null
                    // Only mounts are probed for content. Elsewhere a successful scan clears the mark.
                    || row.getEmptySince() != null && mounted(connection));
            if (back) row.setRecoveredAt(now);
            row.setHealthy(probe.healthy());
            row.setMessage(probe.message());
            row.setCheckedAt(now);
            if (probe.healthy()) row.setOfflineSince(null);
            else if (row.getOfflineSince() == null) row.setOfflineSince(now);
            if (probe.empty()) {
                if (row.getEmptySince() == null) row.setEmptySince(now);
            } else if (probe.healthy() && mounted(connection)) {
                row.setEmptySince(null);
            }
        });
    }

    /** Records that a scan found nothing where the catalog has entries. */
    void markEmpty(UUID connectionId) {
        change(connectionId, row -> {
            if (row.getEmptySince() == null) row.setEmptySince(Instant.now());
        });
    }

    /** Called in the transaction of a successful scan. */
    void clearEmpty(UUID connectionId) { records.clearEmpty(connectionId); }

    private void change(UUID connectionId, Consumer<ConnectionHealthRecord> change) {
        transaction.executeWithoutResult(status -> {
            var connection = storage.findByIdForUpdate(connectionId, ProjectScope.id()).orElse(null);
            if (connection == null) return;
            var row = records.findById(connectionId).orElseGet(() -> {
                var created = new ConnectionHealthRecord();
                created.setConnection(connection);
                created.setHealthy(true);
                return created;
            });
            change.accept(row);
            records.save(row);
        });
    }

    Map<UUID, ConnectionHealthRecord> recorded() {
        return records.inProject(ProjectScope.id()).stream()
                .collect(Collectors.toMap(ConnectionHealthRecord::getConnectionId, Function.identity()));
    }

    /** The last known health of the project's active connections. Does not touch the storage. */
    public List<ConnectionHealthStatus> statuses() {
        UUID project = ProjectScope.id();
        var health = recorded();
        var scans = jobs.scanHistory(project).stream()
                .filter(scan -> scan.getCompletedAt() != null)
                .collect(Collectors.toMap(TransferJobRepository.ScanHistory::getConnectionId,
                        TransferJobRepository.ScanHistory::getCompletedAt));
        var scanning = new HashSet<>(jobs.activeScanSources(project));
        return storage.findByProjectIdOrderByNameAsc(project).stream().filter(StorageConnection::isActive).map(connection -> {
            UUID id = connection.getId();
            var row = health.get(id);
            boolean known = row != null && checkable(connection);
            State state = row != null && row.getEmptySince() != null && row.getOfflineSince() == null ? State.EMPTY
                    : !known || row.getCheckedAt() == null ? State.UNCHECKED
                    : row.isHealthy() ? State.ONLINE : State.OFFLINE;
            return new ConnectionHealthStatus(id, connection.getName(), state,
                    state == State.EMPTY ? EMPTY : state == State.UNCHECKED ? null : row.getMessage(),
                    row == null ? null : row.getCheckedAt(), row == null ? null : row.getOfflineSince(),
                    row == null ? null : row.getEmptySince(), scans.get(id), scanning.contains(id));
        }).toList();
    }
}
