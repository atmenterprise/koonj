package uk.appsthatmatter.koonj.server.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.transaction.support.TransactionTemplate;
import uk.appsthatmatter.koonj.server.connectorruntime.LegacyProviders;
import uk.appsthatmatter.koonj.server.connectorruntime.StorageConnectors;
import uk.appsthatmatter.koonj.server.dto.ConnectionHealth;
import uk.appsthatmatter.koonj.server.dto.ConnectionHealthStatus;
import uk.appsthatmatter.koonj.server.dto.ConnectionHealthStatus.State;
import uk.appsthatmatter.koonj.server.dto.JobResponse;
import uk.appsthatmatter.koonj.server.entity.*;
import uk.appsthatmatter.koonj.server.repository.ConnectionHealthRepository;
import uk.appsthatmatter.koonj.server.repository.FileMetadataRepository;
import uk.appsthatmatter.koonj.server.repository.StorageConnectionRepository;
import uk.appsthatmatter.koonj.server.repository.TransferJobRepository;
import uk.appsthatmatter.koonj.server.security.ProjectScope;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:connection-health;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa", "spring.datasource.password=", "spring.jpa.hibernate.ddl-auto=create-drop",
        "koonj.connections.check-cron=-", "koonj.connections.check-timeout=2s"
})
class ConnectionHealthIntegrationTest {
    @TempDir Path temp;
    @Autowired StorageConnectionRepository connections;
    @Autowired FileMetadataRepository files;
    @Autowired TransferJobRepository jobRepository;
    @Autowired CatalogScanService catalog;
    @Autowired CatalogSyncService sync;
    @Autowired ConnectionHealthService health;
    @Autowired JobService jobs;
    @Autowired JdbcTemplate jdbc;
    @Autowired StorageConnectors connectors;
    @Autowired ConnectionHealthRepository records;
    @Autowired TransferReservations reservations;
    @Autowired TransactionTemplate transaction;
    private Path root;
    private Path away;
    private StorageConnection source;

    @BeforeEach
    void source() throws IOException {
        root = Files.createDirectory(temp.resolve("mount"));
        away = temp.resolve("away");
        Files.writeString(root.resolve("report"), "contents");
        source = connection(root);
    }

    @AfterEach
    void retire() {
        connections.findAll().forEach(connection -> {
            connection.setActive(false);
            connections.saveAndFlush(connection);
        });
    }

    @Test
    void keepsTheCatalogOfOfflineStorageAndScansOnceWhenItReturns() throws IOException {
        finished(catalog.submit(source.getId()));
        Files.move(root, away);
        check(true);
        check(true);
        assertThat(status().state()).isEqualTo(State.OFFLINE);
        assertThat(status().offlineSince()).isNotNull();
        assertThat(status().lastScanAt()).isNotNull();
        assertThat(automatic()).isEmpty();
        assertThatThrownBy(() -> catalog.submit(source.getId())).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("502").hasMessageContaining("not reachable");
        assertThat(catalog.submitSources().unavailableCount()).isEqualTo(1);
        assertThat(files.findByConnectionId(source.getId())).hasSize(1);

        Files.move(away, root);
        Files.writeString(root.resolve("added"), "while offline");
        check(false);
        assertThat(status().state()).isEqualTo(State.ONLINE);
        var scan = automatic();
        assertThat(scan).hasSize(1);
        await().atMost(Duration.ofSeconds(10)).until(() -> files.findByConnectionId(source.getId()).size() == 2);
        idle();
        check(false);
        check(true);
        assertThat(automatic()).hasSize(1);
    }

    @Test
    void anUnstableMountIsScannedAtMostOnceAnHour() throws IOException {
        finished(catalog.submit(source.getId()));
        outage();
        assertThat(automatic()).hasSize(1);
        outage();
        assertThat(automatic()).hasSize(1);
        jdbc.update("update transfer_jobs set created_at = ? where automatic = true",
                Timestamp.from(Instant.now().minus(Duration.ofMinutes(61))));
        check(false);
        assertThat(automatic()).hasSize(2);
        idle();
    }

    @Test
    void anEmptiedMountKeepsItsCatalogUntilConfirmed() throws IOException {
        finished(catalog.submit(source.getId()));
        Files.move(root, away);
        Files.createDirectory(root);
        check(true);
        assertThat(status().state()).isEqualTo(State.EMPTY);
        assertThat(automatic()).isEmpty();
        assertThatThrownBy(() -> catalog.submit(source.getId())).hasMessageContaining("409").hasMessageContaining("catalog was kept");
        // A mount can also drop after the scan was queued.
        var late = jobs.createScan(source.getId(), false, false);
        catalog.execute(late);
        assertThat(finished(JobResponse.from(late)).status()).isEqualTo(TransferJob.Status.FAILED);
        assertThat(files.findByConnectionId(source.getId())).hasSize(1);

        Files.delete(root);
        Files.move(away, root);
        check(false);
        assertThat(status().state()).isEqualTo(State.ONLINE);
        assertThat(automatic()).hasSize(1);
        idle();

        Files.delete(root.resolve("report"));
        assertThat(finished(catalog.submit(source.getId(), true)).status()).isEqualTo(TransferJob.Status.COMPLETED);
        assertThat(files.findByConnectionId(source.getId())).isEmpty();
        assertThat(status().state()).isEqualTo(State.ONLINE);
    }

    @Test
    void scansAnOldCatalogOnlyWhenSomeoneOpensTheProject() {
        var first = finished(catalog.submit(source.getId()));
        var neverScanned = connection(temp);
        jdbc.update("update transfer_jobs set created_at = ? where id = ?",
                Timestamp.from(Instant.now().minus(Duration.ofHours(25))), first.id());
        check(false);
        assertThat(automatic()).isEmpty();
        check(true);
        assertThat(automatic()).singleElement().satisfies(job -> {
            assertThat(job.getSourceConnectionId()).isEqualTo(source.getId()).isNotEqualTo(neverScanned.getId());
            assertThat(job.getOwnerSubject()).isNull();
            assertThat(job.getTriggeredBy()).isEqualTo("System");
        });
        idle();
    }

    @Test
    void hungStorageTimesOutWithoutPilingUpChecks() {
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var hung = new ConnectionService(null, null, null, null, null, null, null, null, null, null, null, null, null) {
            @Override public ConnectionHealth connectivity(UUID id) {
                calls.incrementAndGet();
                try {
                    release.await();
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                }
                return new ConnectionHealth(id, true, "late");
            }
        };
        var checks = new ConnectionHealthService(hung, connectors, connections, records, files, jobRepository,
                reservations, jobs, transaction, Duration.ofMillis(300));
        try {
            checks.check(List.of(source));
            checks.check(List.of(source));
            assertThat(status().state()).isEqualTo(State.OFFLINE);
            assertThat(status().message()).contains("did not respond");
            assertThat(calls).hasValue(1);
        } finally {
            release.countDown();
        }
    }

    @Test
    void healthAndAutomaticJobsStayInTheirProject() throws IOException {
        finished(catalog.submit(source.getId()));
        outage();
        var job = automatic().getFirst();
        idle();
        ProjectScope.run(UUID.randomUUID(), () -> {
            assertThat(health.statuses()).isEmpty();
            assertThatThrownBy(() -> jobs.get(job.getId())).hasMessageContaining("404");
            assertThatThrownBy(() -> catalog.submit(source.getId())).hasMessageContaining("404");
        });
        // Someone other than the "owner" sees it, unlike a scan that another user started.
        var security = org.springframework.security.core.context.SecurityContextHolder.getContext();
        security.setAuthentication(new org.springframework.security.authentication.TestingAuthenticationToken("other", "", List.of()));
        try {
            assertThat(jobs.get(job.getId()).triggeredBy()).isEqualTo("System");
            assertThat(jobs.list(PageRequest.ofSize(50)).content()).extracting(JobResponse::id).contains(job.getId())
                    .allSatisfy(id -> assertThat(jobRepository.findById(id).orElseThrow().isAutomatic()).isTrue());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    private void outage() throws IOException {
        Files.move(root, away);
        check(false);
        Files.move(away, root);
        check(false);
        idle();
    }

    private void check(boolean opened) { sync.check(Instant.now().plusSeconds(60), null, opened); }

    private ConnectionHealthStatus status() {
        return health.statuses().stream().filter(item -> item.connectionId().equals(source.getId())).findFirst().orElseThrow();
    }

    private List<TransferJob> automatic() {
        return jobRepository.findAll().stream().filter(TransferJob::isAutomatic)
                .filter(job -> connections.findById(job.getSourceConnectionId()).orElseThrow().isActive()).toList();
    }

    private void idle() {
        await().atMost(Duration.ofSeconds(10)).until(() -> !jobs.hasActiveScan(source.getId()));
    }

    private JobResponse finished(JobResponse accepted) {
        await().pollInSameThread().atMost(Duration.ofSeconds(10)).until(() -> jobs.get(accepted.id()).completedAt() != null);
        return jobs.get(accepted.id());
    }

    private StorageConnection connection(Path location) {
        var connection = new StorageConnection();
        var mapping = LegacyProviders.of(ProviderType.LOCAL);
        connection.setAuthMode(StorageAuthMode.HOST_IDENTITY);
        connection.setName(UUID.randomUUID().toString());
        connection.setProviderType(ProviderType.LOCAL);
        connection.setConnectorId(mapping.connectorId());
        connection.setPreset(mapping.preset());
        connection.setOptions(new LinkedHashMap<>());
        connection.setRole(StorageRole.SOURCE);
        connection.setBasePathOrBucket(location.toString());
        return connections.saveAndFlush(connection);
    }
}
