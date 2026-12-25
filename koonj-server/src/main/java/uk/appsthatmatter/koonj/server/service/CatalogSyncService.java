package uk.appsthatmatter.koonj.server.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import uk.appsthatmatter.koonj.server.entity.ConnectionHealthRecord;
import uk.appsthatmatter.koonj.server.entity.StorageConnection;
import uk.appsthatmatter.koonj.server.entity.StorageRole;
import uk.appsthatmatter.koonj.server.repository.StorageConnectionRepository;
import uk.appsthatmatter.koonj.server.repository.TransferJobRepository;
import uk.appsthatmatter.koonj.server.security.ProjectScope;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Checks a project's connections and scans the sources whose catalog may have fallen behind. */
@Service
public class CatalogSyncService {
    private static final Logger LOG = LoggerFactory.getLogger(CatalogSyncService.class);
    /** Results younger than this are reused, so many people signing in do not multiply checks. */
    private static final Duration REUSE = Duration.ofSeconds(30);
    private final StorageConnectionRepository storage;
    private final TransferJobRepository jobs;
    private final ConnectionHealthService health;
    private final CatalogScanService catalog;
    private final Duration syncAfter;

    CatalogSyncService(StorageConnectionRepository storage, TransferJobRepository jobs, ConnectionHealthService health,
                       CatalogScanService catalog, @Value("${koonj.connections.sync-after:24h}") Duration syncAfter) {
        this.storage = storage;
        this.jobs = jobs;
        this.health = health;
        this.catalog = catalog;
        this.syncAfter = syncAfter;
    }

    /**
     * Starts the check made when someone opens the project, and returns the time from which results are current.
     * With {@code connectionId}, checks that connection even if it was checked a moment ago.
     */
    public Instant checkInBackground(UUID connectionId) {
        UUID project = ProjectScope.id();
        Instant now = Instant.now();
        Instant current = connectionId == null ? now.minus(REUSE) : now;
        Thread.ofVirtual().name("koonj-catalog-sync").start(() -> ProjectScope.run(project, () -> {
            try {
                check(current, connectionId, true);
            } catch (RuntimeException failure) {
                LOG.warn("Could not check the connections of project {}", project, failure);
            }
        }));
        return current;
    }

    /** Checks the current project's active connections on the server's schedule. */
    public void checkScheduled() {
        check(Instant.now().minus(REUSE), null, false);
    }

    void check(Instant current, UUID connectionId, boolean opened) {
        var known = health.recorded();
        var targets = storage.findByProjectIdOrderByNameAsc(ProjectScope.id()).stream()
                .filter(connection -> connection.isActive() && health.checkable(connection))
                .filter(connection -> connectionId == null || connectionId.equals(connection.getId())).toList();
        health.check(targets.stream().filter(connection -> {
            var row = known.get(connection.getId());
            return row == null || row.getCheckedAt() == null || row.getCheckedAt().isBefore(current);
        }).toList());

        var results = health.recorded();
        var history = jobs.scanHistory(ProjectScope.id()).stream()
                .collect(Collectors.toMap(TransferJobRepository.ScanHistory::getConnectionId, Function.identity()));
        for (StorageConnection connection : targets) {
            if (connection.getRole() != StorageRole.TARGET
                    && behind(results.get(connection.getId()), history.get(connection.getId()), opened)) {
                catalog.submitAutomatic(connection.getId());
            }
        }
    }

    private boolean behind(ConnectionHealthRecord row, TransferJobRepository.ScanHistory scans, boolean opened) {
        if (row == null || !row.isHealthy() || row.getEmptySince() != null) return false;
        // The first scan stays the user's choice.
        if (scans == null || scans.getCompletedAt() == null) return false;
        Instant last = scans.getLastCreatedAt();
        if (row.getRecoveredAt() != null && last.isBefore(row.getRecoveredAt())) return true;
        return opened && syncAfter.isPositive() && last.isBefore(Instant.now().minus(syncAfter));
    }
}
