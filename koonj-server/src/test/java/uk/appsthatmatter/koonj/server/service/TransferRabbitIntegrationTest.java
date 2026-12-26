package uk.appsthatmatter.koonj.server.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.web.server.ResponseStatusException;
import uk.appsthatmatter.koonj.server.KoonjServerApplication;
import uk.appsthatmatter.koonj.server.connectorruntime.LegacyProviders;
import uk.appsthatmatter.koonj.server.connector.StoragePaths;
import uk.appsthatmatter.koonj.server.dto.PolicyRequest;
import uk.appsthatmatter.koonj.server.dto.TransferLimitsRequest;
import uk.appsthatmatter.koonj.server.dto.TransferRequest;
import uk.appsthatmatter.koonj.server.entity.ArchiveMode;
import uk.appsthatmatter.koonj.server.entity.Compression;
import uk.appsthatmatter.koonj.server.entity.Project;
import uk.appsthatmatter.koonj.server.entity.PolicyDefinition;
import uk.appsthatmatter.koonj.server.entity.PolicyRun;
import uk.appsthatmatter.koonj.server.entity.ProviderType;
import uk.appsthatmatter.koonj.server.entity.StorageConnection;
import uk.appsthatmatter.koonj.server.entity.StorageAuthMode;
import uk.appsthatmatter.koonj.server.entity.StorageRole;
import uk.appsthatmatter.koonj.server.repository.FileMetadataRepository;
import uk.appsthatmatter.koonj.server.repository.ProjectRepository;
import uk.appsthatmatter.koonj.server.repository.StorageConnectionRepository;
import uk.appsthatmatter.koonj.server.repository.TransferJobRepository;
import uk.appsthatmatter.koonj.server.repository.TransferReservationRepository;
import uk.appsthatmatter.koonj.server.security.ProjectScope;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static uk.appsthatmatter.koonj.server.entity.TransferJob.Operation.ARCHIVE;
import static uk.appsthatmatter.koonj.server.entity.TransferJob.Operation.RECALL;
import static uk.appsthatmatter.koonj.server.entity.TransferJob.Status.*;

@EnabledIfEnvironmentVariable(named = "KOONJ_TRANSFER_IT_POSTGRES_URL", matches = ".+")
class TransferRabbitIntegrationTest {
    private static final TestBucket OBJECTS = new TestBucket();

    @TempDir Path root;

    @Test
    void dispatchesAcrossReplicasWhileRejectingOverlapAndDuplicateDeliveries() throws Exception {
        var selected = Files.createDirectory(root.resolve("selected"));
        Files.writeString(selected.resolve("report"), "selected report");
        Files.writeString(root.resolve("separate"), "separate report");
        try (var api = application(false)) {
            var local = connection(api, ProviderType.LOCAL, root.toString());
            var bucket = connection(api, ProviderType.MINIO, "transfer-" + UUID.randomUUID());
            var alias = connection(api, ProviderType.MINIO, bucket.getBasePathOrBucket());
            var submissions = api.getBean(FileTransferService.class);
            var jobs = api.getBean(TransferJobRepository.class);
            var first = submissions.submit(ARCHIVE, request(local, bucket, "selected/", ArchiveMode.PURGE));
            assertThat(jobs.findById(first.id()).orElseThrow().getStatus()).isEqualTo(PENDING);
            assertThatThrownBy(() -> submissions.submit(RECALL, request(alias, local, "selected/report", ArchiveMode.COPY)))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("409");

            var gate = OBJECTS.blockRead(StoragePaths.ARCHIVE_STAGING_PREFIX, 2, Duration.ofSeconds(30));
            try (var worker = application(true)) {
                await().atMost(Duration.ofSeconds(10))
                        .until(() -> jobs.findById(first.id()).orElseThrow().getStatus() == RUNNING);
                var running = jobs.findById(first.id()).orElseThrow();
                try (var replica = application(false)) {
                    assertThat(jobs.findById(first.id()).orElseThrow().getWorkerAttempt()).isEqualTo(running.getWorkerAttempt());
                    worker.getBean(RabbitTemplate.class).convertAndSend(TransferRabbit.EXCHANGE,
                            TransferRabbit.route("default", false), first.id() + ":" + running.getDispatchGeneration());

                    UUID otherProject = UUID.randomUUID();
                    replica.getBean(ProjectRepository.class).saveAndFlush(new Project(otherProject, "Other project"));
                    var otherLocal = connection(replica, ProviderType.LOCAL, root.toString(), otherProject);
                    var otherBucket = connection(replica, ProviderType.MINIO, bucket.getBasePathOrBucket(), otherProject);
                    var secondId = new AtomicReference<UUID>();
                    var otherTransfers = replica.getBean(FileTransferService.class);
                    try {
                        ProjectScope.run(otherProject, () -> {
                            assertThatThrownBy(() -> otherTransfers.submit(RECALL,
                                    request(otherBucket, otherLocal, "selected/report", ArchiveMode.COPY)))
                                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("409");
                            secondId.set(otherTransfers.submit(ARCHIVE,
                                    request(otherLocal, otherBucket, "separate", ArchiveMode.COPY)).id());
                        });
                        gate.awaitRead();
                        var active = jobs.findById(first.id()).orElseThrow();
                        assertThat(active.getStatus()).as(active.getDetails()).isEqualTo(RUNNING);
                        assertThat(jobs.findById(secondId.get()).orElseThrow().getStatus()).isEqualTo(RUNNING);
                        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                                assertThat(api.getBean(JobService.class).activeArchives(local.getId()))
                                        .anySatisfy(activity -> assertThat(activity.currentFiles()).contains("selected/report")));
                        assertThat(jobs.findById(first.id()).orElseThrow().getWorkerAttempt()).isEqualTo(running.getWorkerAttempt());
                    } finally {
                        gate.release().countDown();
                    }
                    await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                        assertThat(jobs.findById(first.id()).orElseThrow().getStatus()).isEqualTo(COMPLETED);
                        assertThat(jobs.findById(secondId.get()).orElseThrow().getStatus()).isEqualTo(COMPLETED);
                    });
                }
                assertThat(api.getBean(TransferReservationRepository.class).findByJobId(first.id())).isEmpty();
                var file = api.getBean(FileMetadataRepository.class)
                        .findByConnectionIdAndRelativePath(local.getId(), "selected/report").orElseThrow();
                OBJECTS.coldReady(Instant.now().plus(Duration.ofHours(5)));
                try {
                    assertThat(submissions.recallSync(file.getId(), 10).status()).isEqualTo("RESTORING_GLACIER");
                    assertThatThrownBy(() -> submissions.submit(RECALL, request(bucket, local, "selected/report", ArchiveMode.COPY)))
                            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("409");
                    assertThat(worker.getBean(FileTransferService.class).recallSync(file.getId(), 5).status())
                            .isEqualTo("RESTORING_GLACIER");
                } finally {
                    OBJECTS.coldReady(null);
                }
                await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                    assertThat(Files.isSymbolicLink(selected.resolve("report"))).isFalse();
                    assertThat(selected.resolve("report")).hasContent("selected report");
                });
            } finally {
                gate.release().countDown();
            }
        }
    }

    @Test
    void compressesAndExtractsAFolderOnAWorker() throws Exception {
        var folder = Files.createDirectories(root.resolve("year/nested"));
        Files.writeString(folder.resolve("report"), "yearly report");
        try (var api = application(false); var worker = application(true)) {
            var local = connection(api, ProviderType.LOCAL, root.toString());
            var bucket = connection(api, ProviderType.MINIO, "transfer-" + UUID.randomUUID());
            var transfers = api.getBean(FileTransferService.class);
            var jobs = api.getBean(TransferJobRepository.class);
            var archive = transfers.submit(ARCHIVE, new TransferRequest(local.getId(), bucket.getId(), List.of("year/"), null, null,
                    ArchiveMode.PURGE, false, null, Compression.TAR_GZ, false));
            await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
                var job = jobs.findById(archive.id()).orElseThrow();
                assertThat(job.getStatus()).as(job.getDetails()).isEqualTo(COMPLETED);
            });
            assertThat(root.resolve("year")).doesNotExist();
            assertThat(root.resolve("year.tar.gz")).isSymbolicLink();
            var link = api.getBean(FileMetadataRepository.class)
                    .findByConnectionIdAndRelativePath(local.getId(), "year.tar.gz").orElseThrow();
            assertThat(api.getBean(FileLineageService.class).contents(
                    worker.getBean(CatalogScanService.class).get(link.getId()), 0, 10).content())
                    .singleElement().satisfies(entry -> assertThat(entry.path()).isEqualTo("year/nested/report"));

            var recall = transfers.submit(RECALL, new TransferRequest(bucket.getId(), local.getId(), null, List.of(link.getId()), null,
                    null, true, null, null, true));
            await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
                var job = jobs.findById(recall.id()).orElseThrow();
                assertThat(job.getStatus()).as(job.getDetails()).isEqualTo(COMPLETED);
            });
            assertThat(folder.resolve("report")).hasContent("yearly report");
            assertThat(root.resolve("year.tar.gz")).doesNotExist();
            assertThat(OBJECTS.objects).doesNotContainKey("year.tar.gz");
        }
    }

    @Test
    void runsAPolicyOnAWorker() throws Exception {
        Files.setLastModifiedTime(Files.writeString(root.resolve("old"), "old report"), java.nio.file.attribute.FileTime.from(Instant.EPOCH));
        try (var api = application(false); var worker = application(true)) {
            var local = connection(api, ProviderType.LOCAL, root.toString());
            var bucket = connection(api, ProviderType.MINIO, "transfer-" + UUID.randomUUID());
            var policies = api.getBean(PolicyService.class);
            var policy = policies.create(new PolicyRequest("Distributed", true, new PolicyDefinition(ARCHIVE, local.getId(), bucket.getId(), null, null,
                    null, null, 90, null, FileActivity.MODIFIED, ArchiveMode.PURGE, null, true, null, null, null, null), "0 0 2 * * *", "UTC"));
            // The schedulers of both applications continue the run.
            policies.run(policy.id());
            await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
                var run = policies.get(policy.id()).lastRun();
                assertThat(run.state()).as(run.reason()).isEqualTo(PolicyRun.State.COMPLETED);
                assertThat(run.succeededFiles()).isEqualTo(1);
            });
            assertThat(root.resolve("old")).isSymbolicLink();
            assertThat(policies.runDetails(policies.get(policy.id()).lastRun().id()).jobs()).hasSize(2);
            policies.delete(policy.id());
        }
    }

    @Test
    void storesFormatsWithoutConstraintsAndLoadsPlansFromBeforeCompression() {
        try (var api = application(false)) {
            var local = connection(api, ProviderType.LOCAL, root.toString());
            var bucket = connection(api, ProviderType.MINIO, "transfer-" + UUID.randomUUID());
            var job = api.getBean(FileTransferService.class).submit(ARCHIVE, request(local, bucket, "old", ArchiveMode.COPY));
            var jdbc = api.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
            assertThat(jdbc.update("update transfer_jobs set plan = plan - 'compression' - 'extract' where id = ?", job.id())).isOne();
            var plan = api.getBean(TransferJobRepository.class).findById(job.id()).orElseThrow().getPlan();
            assertThat(plan.compression()).isNull();
            assertThat(plan.extract()).isFalse();
            api.getBean(JobService.class).control(job.id(), JobService.Action.STOP, true);
            // Hibernate never widens the check constraint it creates for an enum column.
            assertThat(jdbc.queryForList("select pg_get_constraintdef(oid) from pg_constraint where contype = 'c'", String.class))
                    .isNotEmpty().noneMatch(check -> check.contains("TAR_GZ"));
        }
    }

    @Test
    void sharesLimitsBetweenWorkersAndHoldsBlockedJobs() throws Exception {
        for (String folder : List.of("one", "two")) {
            Files.createDirectories(root.resolve(folder));
            for (int index = 0; index < 4; index++) Files.write(root.resolve(folder).resolve("" + index), new byte[500_000]);
        }
        try (var api = application(false)) {
            var local = connection(api, ProviderType.LOCAL, root.toString());
            var bucket = connection(api, ProviderType.MINIO, "transfer-" + UUID.randomUUID());
            var limits = api.getBean(TransferLimitsService.class);
            var transfers = api.getBean(FileTransferService.class);
            var jobs = api.getBean(TransferJobRepository.class);
            var jdbc = api.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
            limits.save(local.getId(), TransferLimitsIntegrationTest.always(3, null));
            // Left behind by an attempt that ended.
            jdbc.update("insert into transfer_file_slots (id, connection_id, worker_attempt) values (?, ?, ?)",
                    UUID.randomUUID(), local.getId(), UUID.randomUUID());
            var gate = OBJECTS.blockRead(StoragePaths.ARCHIVE_STAGING_PREFIX, 3, Duration.ofSeconds(30));
            var first = transfers.submit(ARCHIVE, request(local, bucket, "one/", ArchiveMode.COPY)).id();
            var second = transfers.submit(ARCHIVE, request(local, bucket, "two/", ArchiveMode.COPY)).id();
            try (var worker = application(true, "--koonj.transfer.rabbit.background-workers=1");
                 var replica = application(true, "--koonj.transfer.rabbit.background-workers=1")) {
                try {
                    await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
                        assertThat(jobs.findById(first).orElseThrow().getStatus()).isEqualTo(RUNNING);
                        assertThat(jobs.findById(second).orElseThrow().getStatus()).isEqualTo(RUNNING);
                    });
                    assertThat(jobs.findById(first).orElseThrow().getWorkerInstance())
                            .isNotEqualTo(jobs.findById(second).orElseThrow().getWorkerInstance());
                    gate.awaitRead();
                    Thread.sleep(1_500);
                    int copying = 0;
                    for (var context : List.of(worker, replica)) {
                        for (var id : List.of(first, second)) copying += context.getBean(JobService.class).activePaths(id).size();
                    }
                    assertThat(copying).isEqualTo(3);
                    assertThat(jdbc.queryForObject("select count(*) from transfer_file_slots where connection_id = ?", Integer.class, local.getId()))
                            .isEqualTo(3);
                } finally {
                    gate.release().countDown();
                }
                for (var id : List.of(first, second)) {
                    await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
                        var job = jobs.findById(id).orElseThrow();
                        assertThat(job.getStatus()).as(job.getDetails()).isEqualTo(COMPLETED);
                    });
                }

                // 4 MB from two processes at 2 MB/s.
                limits.save(local.getId(), TransferLimitsIntegrationTest.always(null, 2_000_000L));
                for (var context : List.of(worker, replica)) context.getBean(TransferThrottle.class).reload(local.getId());
                Instant start = Instant.now();
                var streams = List.of(worker, replica).stream().map(context -> java.util.concurrent.CompletableFuture.runAsync(() -> {
                    try {
                        var connector = new ThrottledConnector(context.getBean(
                                uk.appsthatmatter.koonj.server.connectorruntime.StorageConnectors.class).resolve(local),
                                context.getBean(TransferThrottle.class));
                        for (int index = 0; index < 4; index++) {
                            try (var stream = connector.openReadStream(local, "one/" + index)) {
                                stream.transferTo(java.io.OutputStream.nullOutputStream());
                            }
                        }
                    } catch (java.io.IOException failure) {
                        throw new java.io.UncheckedIOException(failure);
                    }
                })).toList();
                streams.forEach(java.util.concurrent.CompletableFuture::join);
                assertThat(Duration.between(start, Instant.now())).isBetween(Duration.ofMillis(1_900), Duration.ofMillis(3_500));

                limits.save(local.getId(), TransferLimitsIntegrationTest.blockedNow());
                for (var context : List.of(worker, replica)) context.getBean(TransferThrottle.class).reload(local.getId());
                Files.write(root.resolve("three"), new byte[10]);
                var third = transfers.submit(ARCHIVE, request(local, bucket, "three", ArchiveMode.COPY)).id();
                await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                        assertThat(jobs.findById(third).orElseThrow().getHeldUntil()).isNotNull());
                var held = jobs.findById(third).orElseThrow();
                assertThat(held.getStatus()).isEqualTo(PENDING);
                assertThat(held.getWorkerAttempt()).isNull();
                assertThat(held.getDispatchAfter()).isNotNull();
                assertThat(api.getBean(TransferReservationRepository.class).findByJobId(third)).isEmpty();
                limits.save(local.getId(), new TransferLimitsRequest("UTC", List.of()));
                for (var context : List.of(worker, replica)) context.getBean(TransferThrottle.class).reload(local.getId());
                await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
                    var job = jobs.findById(third).orElseThrow();
                    assertThat(job.getStatus()).as(job.getDetails()).isEqualTo(COMPLETED);
                    assertThat(job.getHeldUntil()).isNull();
                });
            } finally {
                gate.release().countDown();
            }
        }
    }

    private static ConfigurableApplicationContext application(boolean worker, String... settings) {
        return new SpringApplicationBuilder(KoonjServerApplication.class, Connectors.class).run(java.util.stream.Stream.concat(java.util.stream.Stream.of(
                "--server.port=0", "--spring.jpa.hibernate.ddl-auto=update",
                "--spring.datasource.url=" + System.getenv("KOONJ_TRANSFER_IT_POSTGRES_URL"),
                "--spring.datasource.username=" + System.getenv().getOrDefault("KOONJ_TRANSFER_IT_USERNAME", "transfer_test"),
                "--spring.datasource.password=" + System.getenv().getOrDefault("KOONJ_TRANSFER_IT_PASSWORD", "transfer_test"),
                "--spring.rabbitmq.host=127.0.0.1",
                "--spring.rabbitmq.port=" + System.getenv().getOrDefault("KOONJ_TRANSFER_IT_RABBIT_PORT", "55637"),
                "--spring.rabbitmq.username=" + System.getenv().getOrDefault("KOONJ_TRANSFER_IT_RABBIT_USERNAME", "transfer_test"),
                "--spring.rabbitmq.password=" + System.getenv().getOrDefault("KOONJ_TRANSFER_IT_RABBIT_PASSWORD", "transfer_test"),
                "--spring.rabbitmq.virtual-host=" + System.getenv().getOrDefault("KOONJ_TRANSFER_IT_RABBIT_VHOST", "transfer_test"),
                "--koonj.transfer.rabbit.enabled=true", "--koonj.transfer.rabbit.worker-enabled=" + worker,
                "--koonj.transfer.rabbit.relay-enabled=" + worker, "--koonj.transfer.rabbit.cold-poll=1s", "--koonj.policies.check-cron=* * * * * *",
                "--koonj.transfer.hold-recheck=1s"), java.util.stream.Stream.of(settings)).toArray(String[]::new));
    }

    private static StorageConnection connection(ConfigurableApplicationContext context, ProviderType provider, String path) {
        return connection(context, provider, path, ProjectScope.LEGACY);
    }

    private static StorageConnection connection(ConfigurableApplicationContext context, ProviderType provider, String path, UUID project) {
        var connection = new StorageConnection();
        connection.setAuthMode(StorageAuthMode.HOST_IDENTITY);
        connection.setProjectId(project);
        connection.setName(UUID.randomUUID().toString());
        var mapping = LegacyProviders.of(provider);
        connection.setProviderType(provider);
        connection.setConnectorId(mapping.connectorId());
        connection.setPreset(mapping.preset());
        connection.setOptions(new java.util.HashMap<>());
        connection.setRole(StorageRole.BOTH);
        connection.setBasePathOrBucket(path);
        return context.getBean(StorageConnectionRepository.class).saveAndFlush(connection);
    }

    private static TransferRequest request(StorageConnection source, StorageConnection target, String path, ArchiveMode mode) {
        return new TransferRequest(source.getId(), target.getId(), List.of(path), null, null, mode, false);
    }

    @TestConfiguration
    static class Connectors {
        /** Registered as the {@code s3} connector, in place of the real one. */
        @Bean
        TestBucket integrationObjects() { return OBJECTS; }
    }
}
