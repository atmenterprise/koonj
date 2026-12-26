package uk.appsthatmatter.koonj.server.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.MockMvc;
import uk.appsthatmatter.koonj.server.connector.StorageConnector;
import uk.appsthatmatter.koonj.server.connector.StoragePaths;
import uk.appsthatmatter.koonj.server.connectorruntime.LegacyProviders;
import uk.appsthatmatter.koonj.server.connectorruntime.StorageConnectors;
import uk.appsthatmatter.koonj.server.dto.TransferLimitsRequest;
import uk.appsthatmatter.koonj.server.dto.TransferRequest;
import uk.appsthatmatter.koonj.server.entity.*;
import uk.appsthatmatter.koonj.server.repository.*;
import uk.appsthatmatter.koonj.server.security.ProjectScope;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static uk.appsthatmatter.koonj.server.entity.TransferJob.Operation.*;
import static uk.appsthatmatter.koonj.server.entity.TransferJob.Status.*;

@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:transfer-limits;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa", "spring.datasource.password=", "spring.jpa.hibernate.ddl-auto=create-drop",
        "koonj.policies.check-cron=-", "koonj.connections.check-cron=-", "koonj.transfer.hold-recheck=200ms"
})
@Import(PhysicalCatalogIntegrationTest.ConnectorConfiguration.class)
class TransferLimitsIntegrationTest {
    @TempDir Path root;
    @Autowired TransferLimitsService limits;
    @Autowired TransferLimitsRepository saved;
    @Autowired TransferThrottle throttle;
    @Autowired StorageConnectors connectors;
    @Autowired TransferJobRepository jobs;
    @Autowired TransferReservationRepository reservations;
    @Autowired JobEventRepository events;
    @Autowired JobService control;
    @Autowired StorageConnectionRepository connections;
    @Autowired ConnectionService connectionService;
    @Autowired CatalogScanService catalog;
    @Autowired FileTransferService transfers;
    @Autowired FileMetadataRepository files;
    @Autowired TestBucket s3;
    @Autowired MockMvc mvc;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;
    @Autowired PhysicalCatalogIntegrationTest.ProjectTestTokens tokens;
    private StorageConnection source;
    private StorageConnection bucket;

    @BeforeEach
    void locations() {
        s3.reset();
        source = connection(ProviderType.LOCAL, root.toString(), ProjectScope.LEGACY);
        bucket = connection(ProviderType.MINIO, "archive", ProjectScope.LEGACY);
    }

    @Test
    void neverCopiesMoreFilesThanTheLimit() throws IOException {
        for (int index = 0; index < 6; index++) write("many/" + index, 100);
        limits.save(source.getId(), always(2, null));
        var gate = s3.blockRead(StoragePaths.ARCHIVE_STAGING_PREFIX, 2);
        UUID job = archive("many/");
        gate.awaitRead();
        assertThat(control.activePaths(job)).hasSize(2);
        assertThat(await().pollDelay(Duration.ofMillis(500)).until(() -> control.activePaths(job).size(), size -> true)).isEqualTo(2);
        gate.release().countDown();
        ended(job, COMPLETED);
        assertThat(s3.objects).hasSize(6);
        // Every slot was given back.
        assertThat(throttle.acquire(jobs.findById(job).orElseThrow())).isNotNull();
        var second = throttle.acquire(jobs.findById(job).orElseThrow());
        assertThat(second).isNotNull();
        assertThat(throttle.acquire(jobs.findById(job).orElseThrow())).isNull();
    }

    @Test
    void sharesBandwidthBetweenStreamsAndFollowsEdits() throws Exception {
        write("a", 2_000_000);
        write("b", 2_000_000);
        limits.save(source.getId(), always(null, 2_000_000L));
        StorageConnector metered = new ThrottledConnector(connectors.resolve(source), throttle);
        Instant start = Instant.now();
        var one = CompletableFuture.runAsync(() -> read(metered, "a"));
        var two = CompletableFuture.runAsync(() -> read(metered, "b"));
        CompletableFuture.allOf(one, two).join();
        assertThat(Duration.between(start, Instant.now())).isBetween(Duration.ofMillis(1_900), Duration.ofMillis(3_000));

        write("c", 20_000_000);
        start = Instant.now();
        var slow = CompletableFuture.runAsync(() -> read(metered, "c"));
        Thread.sleep(500);
        assertThat(slow).isNotDone();
        limits.save(source.getId(), new TransferLimitsRequest("UTC", List.of()));
        slow.join();
        assertThat(Duration.between(start, Instant.now())).isLessThan(Duration.ofSeconds(3));
    }

    @Test
    void holdsAJobThatRunsIntoABlockAndResumesIt() throws IOException {
        for (int index = 0; index < 5; index++) write("many/" + index, 100);
        limits.save(source.getId(), always(1, null));
        var gate = s3.blockRead(StoragePaths.ARCHIVE_STAGING_PREFIX);
        UUID job = archive("many/");
        gate.awaitRead();
        limits.save(source.getId(), blockedNow());
        gate.release().countDown();
        held(job);
        // The file that was being copied is finished, and nothing else started.
        assertThat(s3.objects).hasSize(1);
        assertThat(jobs.findById(job).orElseThrow().getProcessedFiles()).isEqualTo(1);
        assertThat(reservations.findByJobId(job)).isEmpty();

        // The only worker is free for other storage.
        Path elsewhere = Files.createDirectory(root.resolve("elsewhere"));
        Files.writeString(elsewhere.resolve("other"), "other");
        var other = connection(ProviderType.LOCAL, elsewhere.toString(), ProjectScope.LEGACY);
        ended(transfers.submit(ARCHIVE, request(other, bucket, "other")).id(), COMPLETED);
        assertThat(control.get(job).heldUntil()).isAfter(Instant.now());

        limits.save(source.getId(), new TransferLimitsRequest("UTC", List.of()));
        ended(job, COMPLETED);
        var done = jobs.findById(job).orElseThrow();
        assertThat(done.getHeldUntil()).isNull();
        assertThat(done.getProcessedFiles()).isEqualTo(5);
        assertThat(done.getTotalFiles()).isEqualTo(5);
        assertThat(done.getTransferredBytes()).isEqualTo(500);
        assertThat(done.getFailedFiles()).isZero();
        assertThat(messages(job)).filteredOn(message -> message.startsWith("Waiting until")).hasSize(1)
                .first().asString().contains("(UTC)").contains("Transfers on " + source.getName() + " are blocked");
    }

    @Test
    void recallsOnDemandWhileTheConnectionIsBlocked() throws IOException {
        write("data/film", 1_000);
        write("data/later", 1_000);
        UUID first = transfers.submit(ARCHIVE, new TransferRequest(source.getId(), bucket.getId(), List.of("data/film"), null, null,
                ArchiveMode.PURGE, false)).id();
        ended(first, COMPLETED);
        limits.save(source.getId(), blockedNow());
        // Holds the folder that the recalled file is in.
        UUID job = archive("data/later");
        held(job);
        UUID folder = archive("data/");
        held(folder);
        UUID file = files.findByConnectionIdAndRelativePath(source.getId(), "data/film").orElseThrow().getId();
        assertThat(transfers.recallSync(file, 10).status()).isEqualTo("RECALLED");
        assertThat(root.resolve("data/film")).isRegularFile();
        assertThat(control.get(job).heldUntil()).isNotNull();
        control.control(job, JobService.Action.STOP, true);
        control.control(folder, JobService.Action.STOP, true);
    }

    @Test
    void pausesStopsAndScansWhileHeld() throws IOException {
        write("one", 10);
        limits.save(source.getId(), blockedNow());
        UUID job = archive("one");
        held(job);
        assertThat(control.control(job, JobService.Action.PAUSE, true).getStatus()).isEqualTo(PAUSED);
        assertThat(control.get(job).heldUntil()).isNull();
        transfers.execute(control.control(job, JobService.Action.RESUME, true));
        held(job);
        control.control(job, JobService.Action.STOP, true);
        assertThat(control.get(job).status()).isEqualTo(STOPPED);
        assertThat(s3.objects).isEmpty();

        UUID scan = catalog.submit(source.getId()).id();
        held(scan);
        assertThatThrownBy(() -> connectionService.delete(source.getId())).hasMessageContaining("active job");
        limits.save(source.getId(), new TransferLimitsRequest("UTC", List.of()));
        ended(scan, COMPLETED);
    }

    @Test
    void savesPerProjectWithPermission() throws Exception {
        String admin = token("limits-admin", "KOONJ_ADMIN");
        UUID project = UUID.fromString(json.readTree(mvc.perform(post("/api/v1/projects/session").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get(0).get("id").asText());
        var nas = connection(ProviderType.LOCAL, root.toString(), project);
        String body = """
                {"zone":"Europe/London","windows":[{"days":["MONDAY"],"start":"09:00","end":"18:00","mode":"LIMIT","maxFiles":4,"maxBytesPerSecond":50000000}]}""";
        String url = "/api/v1/connections/" + nas.getId() + "/transfer-limits";
        mvc.perform(put(url).header("Authorization", "Bearer " + admin).header(ProjectScope.HEADER, project).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.windows[0].start").value("09:00:00"));
        assertThat(saved.findById(nas.getId()).orElseThrow().getWindows().getFirst().start()).isEqualTo(LocalTime.of(9, 0));
        mvc.perform(get("/api/v1/connections/transfer-limits").header("Authorization", "Bearer " + admin).header(ProjectScope.HEADER, project))
                .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.connectionId=='" + nas.getId() + "')].windows[0].maxFiles").value(4));
        for (String invalid : List.of(body.replace("50000000", "10"), body.replace("\"MONDAY\"", ""), body.replace("Europe/London", "Nowhere"),
                body.replace(":4,", ":65,"), body.replace("\"09:00\"", "null"))) {
            mvc.perform(put(url).header("Authorization", "Bearer " + admin).header(ProjectScope.HEADER, project).contentType(MediaType.APPLICATION_JSON).content(invalid))
                    .andExpect(status().isBadRequest());
        }
        String viewer = token("limits-viewer", "KOONJ_VIEWER");
        String own = json.readTree(mvc.perform(post("/api/v1/projects/session").header("Authorization", "Bearer " + viewer))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get(0).get("id").asText();
        mvc.perform(put(url).header("Authorization", "Bearer " + viewer).header(ProjectScope.HEADER, own)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        // The admin of another project does not reach the connection either.
        String stranger = token("limits-stranger", "KOONJ_ADMIN");
        String elsewhere = json.readTree(mvc.perform(post("/api/v1/projects/session").header("Authorization", "Bearer " + stranger))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get(0).get("id").asText();
        mvc.perform(put(url).header("Authorization", "Bearer " + stranger).header(ProjectScope.HEADER, elsewhere)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isNotFound());

        UUID other = UUID.randomUUID();
        ProjectScope.run(other, () -> {
            assertThat(limits.list()).isEmpty();
            assertThatThrownBy(() -> limits.save(nas.getId(), blockedNow())).hasMessageContaining("404");
        });
        ProjectScope.run(project, () -> connectionService.delete(nas.getId()));
        assertThat(saved.findById(nas.getId())).isEmpty();
    }

    private String token(String subject, String role) {
        tokens.tokens.put(subject, Jwt.withTokenValue(subject).header("alg", "RS256").subject(subject).claim("name", "Alex")
                .claim("email_verified", true).claim("email", subject + "@example.test")
                .claim("realm_access", Map.of("roles", List.of(role))).build());
        return subject;
    }

    private UUID archive(String path) { return transfers.submit(ARCHIVE, request(source, bucket, path)).id(); }

    private static TransferRequest request(StorageConnection from, StorageConnection to, String path) {
        return new TransferRequest(from.getId(), to.getId(), List.of(path), null, null, ArchiveMode.COPY, false);
    }

    private void held(UUID job) {
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            var current = jobs.findById(job).orElseThrow();
            assertThat(current.getHeldUntil()).as(current.getStatus() + " " + current.getDetails()).isNotNull();
            assertThat(current.getStatus()).isEqualTo(PENDING);
        });
    }

    private void ended(UUID job, TransferJob.Status status) {
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            var current = jobs.findById(job).orElseThrow();
            assertThat(current.getStatus()).as(current.getDetails()).isEqualTo(status);
        });
    }

    private List<String> messages(UUID job) {
        return events.findByJobIdOrderByIdAsc(job, org.springframework.data.domain.Pageable.unpaged()).map(JobEvent::getMessage).getContent();
    }

    private void read(StorageConnector connector, String path) {
        try (InputStream stream = connector.openReadStream(source, path)) {
            stream.transferTo(OutputStream.nullOutputStream());
        } catch (IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    private void write(String path, int size) throws IOException {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.write(file, new byte[size]);
    }

    static TransferLimitsRequest always(Integer files, Long bytes) {
        return new TransferLimitsRequest("UTC", List.of(new TransferWindow(EnumSet.allOf(DayOfWeek.class), LocalTime.MIDNIGHT,
                LocalTime.MIDNIGHT, TransferWindow.Mode.LIMIT, files, bytes)));
    }

    static TransferLimitsRequest blockedNow() {
        var now = LocalTime.now(ZoneOffset.UTC);
        return new TransferLimitsRequest("UTC", List.of(new TransferWindow(EnumSet.allOf(DayOfWeek.class), now.minusHours(1),
                now.plusHours(2), TransferWindow.Mode.BLOCK, null, null)));
    }

    private StorageConnection connection(ProviderType provider, String location, UUID project) {
        var connection = new StorageConnection();
        var mapping = LegacyProviders.of(provider);
        connection.setProjectId(project);
        connection.setName(UUID.randomUUID().toString());
        connection.setProviderType(provider);
        connection.setConnectorId(mapping.connectorId());
        connection.setPreset(mapping.preset());
        connection.setOptions(new java.util.HashMap<>());
        connection.setRole(StorageRole.BOTH);
        connection.setBasePathOrBucket(location);
        connection.setAuthMode(StorageAuthMode.HOST_IDENTITY);
        return connections.saveAndFlush(connection);
    }
}
