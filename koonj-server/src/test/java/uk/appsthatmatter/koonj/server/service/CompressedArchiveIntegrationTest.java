package uk.appsthatmatter.koonj.server.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.web.server.ResponseStatusException;
import uk.appsthatmatter.koonj.server.connectorruntime.LegacyProviders;
import uk.appsthatmatter.koonj.server.dto.BundleEntryResponse;
import uk.appsthatmatter.koonj.server.dto.FileResponse;
import uk.appsthatmatter.koonj.server.dto.JobResponse;
import uk.appsthatmatter.koonj.server.dto.TransferRequest;
import uk.appsthatmatter.koonj.server.entity.*;
import uk.appsthatmatter.koonj.server.repository.StorageConnectionRepository;
import uk.appsthatmatter.koonj.server.security.ProjectScope;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static uk.appsthatmatter.koonj.server.entity.TransferJob.Operation.*;
import static uk.appsthatmatter.koonj.server.entity.TransferJob.Status.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:compressed-archive;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa", "spring.datasource.password=", "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Import(PhysicalCatalogIntegrationTest.ConnectorConfiguration.class)
class CompressedArchiveIntegrationTest {
    @TempDir Path root;
    @Autowired StorageConnectionRepository connections;
    @Autowired CatalogScanService catalog;
    @Autowired FileLineageService lineage;
    @Autowired ConnectionService connectionService;
    @Autowired FileTransferService transfers;
    @Autowired JobService jobs;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired TestBucket s3;
    private StorageConnection source;
    private StorageConnection bucket;

    @BeforeEach
    void locations() throws IOException {
        s3.reset();
        source = connection(ProviderType.LOCAL, root.toString());
        bucket = connection(ProviderType.MINIO, "archive");
        Files.createDirectories(root.resolve("projects/2019/nested/deep"));
        Files.writeString(root.resolve("projects/2019/a.txt"), "first ".repeat(500));
        Files.writeString(root.resolve("projects/2019/nested/deep/b.txt"), "second");
        Files.createFile(root.resolve("projects/2019/nested/empty"));
    }

    @ParameterizedTest
    @EnumSource(Compression.class)
    void purgesAFolderIntoOneLinkedFileAndExtractsIt(Compression format) throws IOException {
        String key = format.bundlePath("projects/2019/");
        completed(catalog.submit(source.getId()));
        var archive = archive(format, ArchiveMode.PURGE, "projects/2019/");
        assertThat(completed(archive).totalFiles()).isEqualTo(1);
        assertThat(archive.compression()).isEqualTo(format);
        assertThat(warnings(archive)).isEmpty();

        assertThat(s3.objects).containsOnlyKeys(key);
        assertThat(unpacked(format, key)).containsOnlyKeys("2019/a.txt", "2019/nested/deep/b.txt", "2019/nested/empty");
        assertThat(root.resolve("projects/2019")).doesNotExist();
        assertThat(root.resolve("projects").toFile().list()).containsExactly(key.substring("projects/".length()));
        for (int scan = 0; scan < 2; scan++) {
            var link = entry(source, key);
            assertThat(root.resolve(key)).isSymbolicLink();
            assertThat(link.symlinkTarget()).isEqualTo("koonj-ref://" + link.id());
            assertThat(link.s3Key()).isEqualTo(key);
            assertThat(link.storageState()).isEqualTo(StorageState.ARCHIVED_SYMLINK);
            assertThat(link.compression()).isEqualTo(format);
            assertThat(link.entryCount()).isEqualTo(3);
            assertThat(link.originalSizeBytes()).isEqualTo(3006);
            assertThat(link.sizeBytes()).isEqualTo(s3.objects.get(key).bytes().length);
            assertThat(entry(bucket, key).compression()).isEqualTo(format);
            assertThat(lineage.contents(link, 0, 10).content()).extracting(BundleEntryResponse::path)
                    .containsExactly("projects/2019/a.txt", "projects/2019/nested/deep/b.txt", "projects/2019/nested/empty");
            assertThat(paths(source)).doesNotContain("projects/2019", "projects/2019/a.txt");
            completed(catalog.submit(source.getId()));
            completed(catalog.submit(bucket.getId()));
        }
        assertThat(connectionService.storageUsage().reclaimed()).anySatisfy(saved -> assertThat(saved.toString()).contains("3006"));

        completed(recall(true, true, entry(source, key).id()));
        assertRestored();
        assertThat(root.resolve(key)).doesNotExist();
        assertThat(s3.objects).isEmpty();
        assertThat(entry(source, "projects/2019/a.txt").storageState()).isEqualTo(StorageState.LOCAL_ONLY);
        assertThat(paths(source)).doesNotContain(key);
        assertThat(paths(bucket)).isEmpty();
        assertThat(lineage.forFile(source.getId(), "projects/2019/a.txt", 0, 10).content())
                .extracting(item -> item.operation().name()).containsExactly("RECALL", "ARCHIVE_PURGE");
        completed(catalog.submit(source.getId()));
        assertRestored();
    }

    @ParameterizedTest
    @EnumSource(Compression.class)
    void compressesOneFileAndRecallsItStillCompressed(Compression format) throws IOException {
        Path original = Files.writeString(root.resolve("big.log"), "log ".repeat(1000));
        String key = "big.log" + (format == Compression.ZIP ? ".zip" : ".tar.gz");
        completed(archive(format, ArchiveMode.PURGE, "big.log"));
        assertThat(original).doesNotExist();
        completed(transfers.submit(RECALL, new TransferRequest(bucket.getId(), source.getId(), null, null, null, null, false,
                List.of("/"), null, false)));
        assertThat(root.resolve(key)).isRegularFile().hasBinaryContent(s3.objects.get(key).bytes());
        assertThat(original).doesNotExist();
        assertThat(entry(source, key).storageState()).isEqualTo(StorageState.LOCAL_ONLY);
        assertThat(entry(source, key).compression()).isNull();
        assertThat(unpacked(format, key).get("big.log")).asString().startsWith("log log ");
    }

    @Test
    void copyKeepsOriginalsAndALaterPurgeReusesTheSameObject() throws IOException {
        completed(archive(Compression.ZIP, ArchiveMode.COPY, "projects/2019", "projects/2019/nested/", "projects/2019/a.txt"));
        assertThat(s3.objects).containsOnlyKeys("projects/2019.zip");
        assertRestored();
        var member = entry(source, "projects/2019/a.txt");
        assertThat(member.storageState()).isEqualTo(StorageState.ARCHIVED_COPY);
        assertThat(member.s3Key()).isEqualTo("projects/2019.zip");
        assertThat(lineage.contents(member, 0, 10).content()).isEmpty();
        completed(catalog.submit(source.getId()));
        assertThat(entry(source, "projects/2019/a.txt").storageState()).isEqualTo(StorageState.ARCHIVED_COPY);

        byte[] before = s3.objects.get("projects/2019.zip").bytes();
        Files.setLastModifiedTime(root.resolve("projects/2019/a.txt"), FileTime.from(Instant.parse("2020-01-01T00:00:00Z")));
        completed(archive(Compression.ZIP, ArchiveMode.PURGE, "projects/2019/"));
        assertThat(s3.objects.get("projects/2019.zip").bytes()).isEqualTo(before);
        assertThat(root.resolve("projects/2019")).doesNotExist();
        completed(recall(false, false, entry(source, "projects/2019.zip").id()));
    }

    @Test
    void neverReplacesADifferentArchiveOrAnExistingFile() throws IOException {
        completed(archive(Compression.ZIP, ArchiveMode.COPY, "projects/2019/"));
        byte[] before = s3.objects.get("projects/2019.zip").bytes();
        Files.writeString(root.resolve("projects/2019/c.txt"), "new");
        failed(archive(Compression.ZIP, ArchiveMode.PURGE, "projects/2019/"), "different projects/2019.zip");
        assertThat(s3.objects.get("projects/2019.zip").bytes()).isEqualTo(before);
        assertThat(root.resolve("projects/2019.zip")).doesNotExist();
        assertRestored();

        s3.reset();
        Files.writeString(root.resolve("projects/2019.zip"), "mine");
        failed(archive(Compression.ZIP, ArchiveMode.PURGE, "projects/2019/"), "already exists on the source");
        assertThat(root.resolve("projects/2019.zip")).hasContent("mine");
        assertThat(s3.objects).isEmpty();
        assertRestored();
    }

    @Test
    void corruptionAndConcurrentChangesLeaveTheSourceAlone() throws IOException {
        s3.corruptReads = "projects/2019.zip";
        failed(archive(Compression.ZIP, ArchiveMode.PURGE, "projects/2019/"), "");
        assertUntouched();
        s3.corruptReads = null;

        // Changes one file between the measuring and the final pass.
        var gate = s3.blockRead("projects/2019.zip");
        var changed = archive(Compression.ZIP, ArchiveMode.PURGE, "projects/2019/");
        try {
            gate.awaitRead();
            Files.writeString(root.resolve("projects/2019/nested/empty"), "no longer empty");
        } finally {
            gate.release().countDown();
        }
        failed(changed, "Source changed during archive");
        assertThat(root.resolve("projects/2019/nested/empty")).hasContent("no longer empty");
        Files.writeString(root.resolve("projects/2019/nested/empty"), "");
        assertUntouched();
        completed(archive(Compression.ZIP, ArchiveMode.PURGE, "projects/2019/"));
    }

    @Test
    void keepsFilesAddedMeanwhileAndExistingLinks() throws IOException {
        Files.createSymbolicLink(root.resolve("projects/2019/link"), root.resolve("elsewhere"));
        var gate = s3.blockRead("projects/2019.zip");
        var archive = archive(Compression.ZIP, ArchiveMode.PURGE, "projects/2019/");
        try {
            gate.awaitRead();
            Files.writeString(root.resolve("projects/2019/late.txt"), "late");
        } finally {
            gate.release().countDown();
        }
        completed(archive);
        assertThat(warnings(archive)).anyMatch(text -> text.contains("links were left")).anyMatch(text -> text.contains("folders were kept"));
        assertThat(root.resolve("projects/2019").toFile().list()).containsExactlyInAnyOrder("late.txt", "link");
        failed(archive(Compression.ZIP, ArchiveMode.PURGE, "projects/2019/"), "already links to an archive");
        assertThat(root.resolve("projects/2019/late.txt")).hasContent("late");
    }

    @Test
    void finishesAnInterruptedCleanUpWithoutCompressingAgain() throws IOException {
        Path nested = root.resolve("projects/2019/nested/deep");
        assertThat(nested.toFile().setWritable(false)).isTrue();
        JobResponse first;
        try {
            first = archive(Compression.ZIP, ArchiveMode.PURGE, "projects/2019/");
            completed(first);
        } finally {
            nested.toFile().setWritable(true);
        }
        assertThat(warnings(first)).anyMatch(text -> text.contains("could not be removed"));
        assertThat(entry(source, "projects/2019/nested/deep/b.txt").storageState()).isEqualTo(StorageState.ARCHIVED_COPY);
        assertThat(nested.resolve("b.txt")).hasContent("second");

        var written = s3.objects.get("projects/2019.zip");
        completed(archive(Compression.ZIP, ArchiveMode.PURGE, "projects/2019/"));
        assertThat(s3.objects.get("projects/2019.zip")).isSameAs(written);
        assertThat(root.resolve("projects/2019")).doesNotExist();
        assertThat(root.resolve("projects/2019.zip")).isSymbolicLink();
    }

    @Test
    void extractionSkipsIdenticalFilesAndRefusesConflictsBeforeRecalling() throws IOException {
        completed(archive(Compression.ZIP, ArchiveMode.PURGE, "projects/2019/"));
        UUID link = entry(source, "projects/2019.zip").id();
        Files.createDirectories(root.resolve("projects/2019"));
        Path conflict = Files.writeString(root.resolve("projects/2019/a.txt"), "different");
        failed(recall(true, true, link), "different projects/2019/a.txt already exists");
        assertThat(conflict).hasContent("different");
        assertThat(root.resolve("projects/2019.zip")).isSymbolicLink();
        assertThat(s3.objects).containsOnlyKeys("projects/2019.zip");

        Files.writeString(conflict, "first ".repeat(500));
        completed(recall(true, false, link));
        assertRestored();
        assertThat(s3.objects).containsOnlyKeys("projects/2019.zip");
        assertThat(root.resolve("projects/2019.zip")).doesNotExist();
    }

    @Test
    void extractsFromAMountedFolderSelectionAndRecallsOtherFilesNormally() throws IOException {
        Files.writeString(root.resolve("projects/plain"), "plain");
        completed(archive(null, ArchiveMode.PURGE, "projects/plain"));
        completed(archive(Compression.TAR_GZ, ArchiveMode.PURGE, "projects/2019/"));
        completed(transfers.submit(RECALL, new TransferRequest(bucket.getId(), source.getId(), null, null, null, null, false,
                List.of("projects/"), null, true)));
        assertRestored();
        assertThat(root.resolve("projects/plain")).hasContent("plain");
        assertThat(root.resolve("projects/2019.tar.gz")).doesNotExist();
    }

    @Test
    void rejectsUnusableOptionsOverlapsAndOtherProjects() {
        assertThatIllegalArgumentException().isThrownBy(() -> archive(Compression.ZIP, ArchiveMode.COPY, "/"));
        assertThatIllegalArgumentException().isThrownBy(() -> transfers.submit(RECALL, new TransferRequest(bucket.getId(), source.getId(),
                List.of("x"), null, null, null, false, null, Compression.ZIP, false)));
        assertThatIllegalArgumentException().isThrownBy(() -> transfers.submit(ARCHIVE, new TransferRequest(source.getId(), bucket.getId(),
                List.of("x"), null, null, null, false, null, null, true)));

        var gate = s3.blockRead(".koonj-transfer/");
        var running = archive(Compression.ZIP, ArchiveMode.COPY, "projects/2019/");
        try {
            gate.awaitRead();
            assertThatExceptionOfType(ResponseStatusException.class)
                    .isThrownBy(() -> archive(null, ArchiveMode.COPY, "projects/2019.zip")).withMessageContaining("overlapping");
        } finally {
            gate.release().countDown();
        }
        completed(running);
        UUID object = entry(bucket, "projects/2019.zip").id();
        ProjectScope.run(UUID.randomUUID(), () -> assertThatExceptionOfType(ResponseStatusException.class)
                .isThrownBy(() -> lineage.contents(catalog.get(object), 0, 10)));
    }

    @Test
    void aFailedCatalogCommitLeavesNoLinkOrPlaceholder() throws IOException {
        jdbc.execute("alter table file_movements add constraint reject_packed check (compression is null)");
        try {
            var job = archive(Compression.ZIP, ArchiveMode.PURGE, "projects/2019/");
            assertThat(finished(job).status()).isEqualTo(FAILED);
        } finally {
            jdbc.execute("alter table file_movements drop constraint reject_packed");
        }
        assertUntouched();
        completed(archive(Compression.ZIP, ArchiveMode.PURGE, "projects/2019/"));
    }

    @Test
    void neverExtractsAnythingButTheRecordedFiles() throws IOException {
        completed(archive(Compression.ZIP, ArchiveMode.PURGE, "projects/2019/"));
        var link = entry(source, "projects/2019.zip");
        var hostile = new java.io.ByteArrayOutputStream();
        try (var zip = new java.util.zip.ZipOutputStream(hostile)) {
            zip.putNextEntry(new java.util.zip.ZipEntry("2019/../../escaped"));
            zip.write("escaped".getBytes());
        }
        s3.put("projects/2019.zip", hostile.toByteArray());
        failed(recall(true, true, link.id()), "");
        assertThat(root.resolve("escaped")).doesNotExist();
        assertThat(root.resolve("projects/2019")).doesNotExist();
        assertThat(s3.objects).containsOnlyKeys("projects/2019.zip");
    }

    private void assertRestored() {
        assertThat(root.resolve("projects/2019/a.txt")).hasContent("first ".repeat(500));
        assertThat(root.resolve("projects/2019/nested/deep/b.txt")).hasContent("second");
        assertThat(root.resolve("projects/2019/nested/empty")).isEmptyFile();
    }

    private void assertUntouched() {
        assertRestored();
        assertThat(root.resolve("projects").toFile().list()).containsExactly("2019");
        assertThat(s3.objects).isEmpty();
        assertThat(paths(source)).doesNotContain("projects/2019.zip");
    }

    private Map<String, byte[]> unpacked(Compression format, String key) throws IOException {
        var result = new LinkedHashMap<String, byte[]>();
        BundleCodec.unpack(format, new ByteArrayInputStream(s3.objects.get(key).bytes()),
                (name, content) -> result.put(name, content.readAllBytes()));
        return result;
    }

    private JobResponse archive(Compression format, ArchiveMode mode, String... paths) {
        return transfers.submit(ARCHIVE, new TransferRequest(source.getId(), bucket.getId(), List.of(paths), null, null, mode, false,
                null, format, false));
    }

    private JobResponse recall(boolean extract, boolean delete, UUID id) {
        return transfers.submit(RECALL, new TransferRequest(bucket.getId(), source.getId(), null, List.of(id), null, null, delete,
                null, null, extract));
    }

    private List<String> warnings(JobResponse job) {
        return jobs.events(job.id(), false, PageRequest.of(0, 100)).content().stream()
                .filter(event -> event.level() == JobEvent.Level.WARNING).map(event -> event.message()).toList();
    }

    private JobResponse finished(JobResponse accepted) {
        await().pollInSameThread().atMost(Duration.ofSeconds(10)).until(() -> jobs.get(accepted.id()).completedAt() != null);
        return jobs.get(accepted.id());
    }

    private JobResponse completed(JobResponse accepted) {
        JobResponse job = finished(accepted);
        assertThat(job.status()).as(job.details()).isEqualTo(COMPLETED);
        return job;
    }

    private void failed(JobResponse accepted, String reason) {
        assertThat(finished(accepted).status()).isEqualTo(FAILED);
        assertThat(jobs.fileResults(accepted.id(), true, PageRequest.ofSize(5)).content())
                .singleElement().satisfies(result -> assertThat(result.error()).contains(reason));
    }

    private List<FileResponse> inventory(StorageConnection location) {
        return catalog.list(location.getId(), null, null, PageRequest.of(0, 50)).content();
    }

    private List<String> paths(StorageConnection location) { return inventory(location).stream().map(FileResponse::relativePath).toList(); }

    private FileResponse entry(StorageConnection location, String path) {
        return inventory(location).stream().filter(file -> file.relativePath().equals(path)).findFirst().orElseThrow();
    }

    private StorageConnection connection(ProviderType provider, String location) {
        var connection = new StorageConnection();
        connection.setAuthMode(StorageAuthMode.HOST_IDENTITY);
        connection.setName(UUID.randomUUID().toString());
        var mapping = LegacyProviders.of(provider);
        connection.setProviderType(provider);
        connection.setConnectorId(mapping.connectorId());
        connection.setPreset(mapping.preset());
        connection.setOptions(new LinkedHashMap<>());
        connection.setRole(StorageRole.BOTH);
        connection.setBasePathOrBucket(location);
        return connections.saveAndFlush(connection);
    }
}
