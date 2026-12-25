package uk.appsthatmatter.koonj.server.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.server.ResponseStatusException;
import uk.appsthatmatter.koonj.notification.NotificationChannel;
import uk.appsthatmatter.koonj.notification.NotificationChannelRepository;
import uk.appsthatmatter.koonj.notification.NotificationEvent;
import uk.appsthatmatter.koonj.notification.NotificationOutbox;
import uk.appsthatmatter.koonj.notification.NotificationOutboxRepository;
import uk.appsthatmatter.koonj.server.connectorruntime.LegacyProviders;
import uk.appsthatmatter.koonj.server.dto.PolicyRequest;
import uk.appsthatmatter.koonj.server.dto.PolicyResponse;
import uk.appsthatmatter.koonj.server.dto.TransferRequest;
import uk.appsthatmatter.koonj.server.entity.*;
import uk.appsthatmatter.koonj.server.entity.PolicyRun.State;
import uk.appsthatmatter.koonj.server.repository.*;
import uk.appsthatmatter.koonj.server.security.Permission;
import uk.appsthatmatter.koonj.server.security.ProjectScope;
import uk.appsthatmatter.koonj.server.security.RolePermissions;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static uk.appsthatmatter.koonj.server.entity.TransferJob.Operation.*;

@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:policies;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa", "spring.datasource.password=", "spring.jpa.hibernate.ddl-auto=create-drop",
        "koonj.policies.check-cron=-", "koonj.connections.check-cron=-"
})
@Import(PhysicalCatalogIntegrationTest.ConnectorConfiguration.class)
class PolicyIntegrationTest {
    private static final String NIGHTLY = "0 0 2 * * *";
    private static final FileTime OLD = FileTime.from(Instant.parse("2020-01-01T00:00:00Z"));
    @TempDir Path root;
    @Autowired PolicyService policies;
    @Autowired PolicyScheduler scheduler;
    @Autowired AutomationPolicyRepository saved;
    @Autowired PolicyRunRepository runs;
    @Autowired TransferJobRepository jobs;
    @Autowired JobService control;
    @Autowired StorageConnectionRepository connections;
    @Autowired ConnectionService connectionService;
    @Autowired CatalogScanService catalog;
    @Autowired FileTransferService transfers;
    @Autowired FileMetadataRepository files;
    @Autowired NotificationChannelRepository channels;
    @Autowired NotificationOutboxRepository outbox;
    @Autowired RolePermissions permissions;
    @Autowired JdbcTemplate jdbc;
    @Autowired TestBucket s3;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired PhysicalCatalogIntegrationTest.ProjectTestTokens tokens;
    private StorageConnection source;
    private StorageConnection bucket;

    @BeforeEach
    void locations() {
        s3.reset();
        runs.deleteAll();
        saved.deleteAll();
        outbox.deleteAll();
        source = connection(ProviderType.LOCAL, root.toString(), ProjectScope.LEGACY);
        bucket = connection(ProviderType.MINIO, "archive", ProjectScope.LEGACY);
    }

    @Test
    void scansThenArchivesOnlyWhatTheRuleMatches() throws IOException {
        old("data/big.mov", 3_000);
        old("data/small.mov", 10);
        old("data/notes.txt", 3_000);
        old("other/big.mov", 3_000);
        write("data/new.mov", 3_000);
        var channel = channel("Ops");
        var policy = create(archive().folder("data").categories(FileCategory.VIDEO).min(1_000L).mode(ArchiveMode.PURGE)
                .notify(List.of(channel.getId()), PolicyEvent.STARTED, PolicyEvent.SUCCEEDED));
        assertThat(policy.nextRunAt()).isAfter(Instant.now());

        due(policy.id(), Instant.now().minusSeconds(5));
        scheduler.check(Instant.now());
        var run = finished(policy.id());
        assertThat(run.getState()).as(run.getReason()).isEqualTo(State.COMPLETED);
        assertThat(run.getTrigger()).isEqualTo(PolicyRun.Trigger.SCHEDULE);
        assertThat(run.getSucceededFiles()).isEqualTo(1);
        assertThat(run.getTransferredBytes()).isEqualTo(3_000);
        assertThat(s3.objects).containsOnlyKeys("data/big.mov");
        assertThat(root.resolve("data/big.mov")).isSymbolicLink();
        assertThat(policies.get(policy.id()).nextRunAt()).isAfter(Instant.now());

        var details = policies.runDetails(run.getId());
        assertThat(details.jobs()).extracting(job -> job.operation()).containsExactly(ARCHIVE, SCAN);
        assertThat(details.jobs()).allSatisfy(job -> {
            assertThat(job.policyRunId()).isEqualTo(run.getId());
            assertThat(job.triggeredBy()).isEqualTo("Policy: Nightly");
        });
        assertThat(policyEvents()).extracting(row -> row.getEvent().details().get("result")).containsExactly("STARTED", "COMPLETED");
        assertThat(policyEvents()).allSatisfy(row -> assertThat(row.getChannelIds()).containsExactly(channel.getId()));
        assertThat(outbox.findAll()).noneMatch(row -> row.getEvent().type() == NotificationEvent.Type.LARGE_BATCH_COMPLETED);
    }

    @Test
    void previewCountsWithoutTransferring() throws IOException {
        old("a.mov", 3_000);
        old("b.mov", 2_000);
        old("c.mov", 1_000);
        completed(catalog.submit(source.getId()).id());
        long before = jobs.count();
        var preview = policies.preview(new PolicyRequest.Preview(archive().limits(null, 4_500L).build(), NIGHTLY, "Europe/London"));
        assertThat(preview.matching().fileCount()).isEqualTo(3);
        assertThat(preview.matching().sizeBytes()).isEqualTo(6_000);
        assertThat(preview.mostPerRun().sizeBytes()).isEqualTo(4_500);
        // b.mov no longer fits after a.mov, but c.mov does.
        assertThat(preview.samples()).extracting(PolicyResponse.Sample::path).containsExactly("a.mov", "c.mov");
        assertThat(preview.nextRuns()).hasSize(5).isSorted();
        assertThat(preview.lastScannedAt()).isNotNull();
        assertThat(jobs.count()).isEqualTo(before);
        assertThat(runs.count()).isZero();
        assertThat(s3.objects).isEmpty();
    }

    @Test
    void continuesInBatchesUntilNothingMatches() throws IOException {
        int count = PolicySelection.BATCH_FILES + 3;
        for (int index = 0; index < count; index++) old("many/" + index, 1 + index % 7);
        var run = run(create(archive()).id());
        assertThat(run.getState()).as(run.getReason()).isEqualTo(State.COMPLETED);
        assertThat(run.getBatches()).isEqualTo(2);
        assertThat(run.getMatchedFiles()).isEqualTo(count);
        assertThat(run.getSucceededFiles()).isEqualTo(count);
        assertThat(s3.objects).hasSize(count);
    }

    @Test
    void stopsAtItsLimitAndTheNextRunGoesOn() throws IOException {
        for (int index = 1; index <= 3; index++) old("file" + index, index * 100);
        UUID policy = create(archive().limits(2L, null)).id();
        var first = run(policy);
        assertThat(first.getState()).isEqualTo(State.COMPLETED);
        assertThat(first.getReason()).contains("limit");
        assertThat(s3.objects).containsOnlyKeys("file3", "file2");
        var second = run(policy);
        assertThat(second.getSucceededFiles()).isEqualTo(1);
        assertThat(second.getReason()).isNull();
        assertThat(run(policy).getState()).isEqualTo(State.NO_MATCHES);

        old("huge", 5_000);
        var tooLarge = run(create(archive().limits(null, 1_000L)).id());
        assertThat(tooLarge.getState()).isEqualTo(State.NO_MATCHES);
        assertThat(tooLarge.getReason()).contains("none fits");
    }

    @Test
    void triesAFailingFileOncePerRun() throws IOException {
        old("bad", 900);
        old("good", 100);
        assertThat(root.resolve("bad").toFile().setReadable(false)).isTrue();
        UUID policy = create(archive().limits(1L, null).notify(List.of(channel("Ops").getId()), PolicyEvent.FAILED)).id();
        var run = run(policy);
        // The first batch holds only the failing file, so the run ends there.
        assertThat(run.getState()).isEqualTo(State.FAILED);
        assertThat(run.getFailedFiles()).isEqualTo(1);
        assertThat(run.getBatches()).isEqualTo(1);
        assertThat(policyEvents()).singleElement().satisfies(row -> assertThat(row.getEvent().details()).containsEntry("result", "FAILED"));

        var wide = run(create(archive()).id());
        assertThat(wide.getState()).as(wide.getReason()).isEqualTo(State.PARTIAL_FAILURE);
        assertThat(wide.getSucceededFiles()).isEqualTo(1);
        assertThat(wide.getFailedFiles()).isEqualTo(1);
        assertThat(wide.getBatches()).isEqualTo(1);
    }

    @Test
    void oneOfTwoServersStartsADuePolicy() throws IOException {
        old("file", 100);
        UUID policy = create(archive()).id();
        due(policy, Instant.now().minusSeconds(5));
        Instant now = Instant.now();
        CompletableFuture.allOf(CompletableFuture.runAsync(() -> scheduler.check(now)), CompletableFuture.runAsync(() -> scheduler.check(now))).join();
        finished(policy);
        assertThat(runs.findAll()).hasSize(1);
        assertThat(jobs.findByProjectIdAndPolicyRunIdOrderByCreatedAtDesc(ProjectScope.LEGACY, runs.findAll().getFirst().getId(),
                org.springframework.data.domain.PageRequest.ofSize(10))).hasSize(2);
    }

    @Test
    void skipsLateAndOverlappingRuns() throws IOException {
        old("file", 100);
        UUID policy = create(archive().notify(List.of(channel("Ops").getId()), PolicyEvent.FAILED)).id();
        due(policy, Instant.now().minus(PolicyScheduler.MAX_DELAY).minusSeconds(60));
        scheduler.check(Instant.now());
        assertThat(runs.findAll()).singleElement().satisfies(run -> {
            assertThat(run.getState()).isEqualTo(State.SKIPPED);
            assertThat(run.getReason()).contains("not running");
        });
        assertThat(policies.get(policy).nextRunAt()).isAfter(Instant.now());
        assertThat(policyEvents()).hasSize(1);

        var gate = s3.blockRead(".koonj-transfer/");
        try {
            policies.run(policy);
            await().pollInSameThread().atMost(Duration.ofSeconds(10)).until(() -> {
                scheduler.check(Instant.now());
                return gate.entered().getCount() == 0;
            });
            for (int occurrence = 0; occurrence < 3; occurrence++) {
                due(policy, Instant.now().minusSeconds(5));
                scheduler.check(Instant.now());
            }
            assertThat(runs.findAll()).filteredOn(run -> run.getState() == State.SKIPPED).hasSize(2);
            assertThatExceptionOfType(ResponseStatusException.class).isThrownBy(() -> policies.run(policy)).withMessageContaining("already running");
            assertThatExceptionOfType(ResponseStatusException.class).isThrownBy(() -> policies.delete(policy)).withMessageContaining("Stop the run");
        } finally {
            gate.release().countDown();
        }
        await().pollInSameThread().atMost(Duration.ofSeconds(10)).until(() -> {
            scheduler.check(Instant.now());
            return runs.findAll().stream().noneMatch(run -> run.getState().active());
        });
    }

    @Test
    void waitsForBusyStorageThenGoesOnOrGivesUp() throws IOException {
        old("file", 100);
        old("other", 100);
        completed(catalog.submit(source.getId()).id());
        var gate = s3.blockRead(".koonj-transfer/");
        UUID patient = create(archive()).id();
        UUID stopped = create(archive()).id();
        UUID blocking = transfers.submit(ARCHIVE, new TransferRequest(source.getId(), bucket.getId(), List.of("file"), null, null, ArchiveMode.COPY, false)).id();
        try {
            gate.awaitRead();
            assertThat(policies.run(patient).state()).isEqualTo(State.WAITING);
            var waiting = policies.run(stopped);
            assertThat(waiting.state()).isEqualTo(State.WAITING);
            assertThat(waiting.reason()).contains("overlapping");
            assertThat(policies.stop(waiting.id()).state()).isEqualTo(State.STOPPED);

            UUID expired = create(archive()).id();
            policies.run(expired);
            // Otherwise their schedule could fall into the hours that are skipped here.
            for (UUID policy : List.of(patient, stopped, expired)) policies.setEnabled(policy, false);
            scheduler.check(Instant.now().plus(PolicyScheduler.MAX_WAIT).plusSeconds(60));
            assertThat(latest(expired).getState()).isEqualTo(State.FAILED);
            assertThat(latest(expired).getReason()).contains("Gave up after waiting");
            assertThat(latest(patient).getState()).isEqualTo(State.FAILED);
            policies.run(patient);
        } finally {
            gate.release().countDown();
        }
        completed(blocking);
        var run = finished(patient);
        assertThat(run.getState()).as(run.getReason()).isEqualTo(State.COMPLETED);
        assertThat(run.getSucceededFiles()).isEqualTo(1);
    }

    @Test
    void stoppingTheRunOrItsJobEndsTheRun() throws IOException {
        old("file", 100);
        UUID policy = create(archive().scanFirst(false)).id();
        completed(catalog.submit(source.getId()).id());
        for (boolean wholeRun : new boolean[]{true, false}) {
            var gate = s3.blockRead(".koonj-transfer/");
            var started = policies.run(policy);
            try {
                gate.awaitRead();
                if (wholeRun) policies.stop(started.id());
                else control.control(started.currentJobId(), JobService.Action.STOP, false);
            } finally {
                gate.release().countDown();
            }
            var run = finished(policy);
            assertThat(run.getState()).isIn(State.STOPPED);
            assertThat(run.getReason()).contains("topped");
            s3.reset();
            jdbc.update("update file_metadata set storage_state = 'LOCAL_ONLY', s3_key = null, target_connection_id = null where source_connection_id = ?", source.getId());
        }
    }

    @Test
    void recallsAFolderByTypeSizeAndDateAndDoesNotArchiveItAgain() throws IOException {
        old("shots/a.mov", 3_000);
        old("shots/b.mov", 10);
        old("shots/c.txt", 3_000);
        old("shots/early.mov", 3_000);
        old("elsewhere/d.mov", 3_000);
        UUID purge = create(archive().mode(ArchiveMode.PURGE)).id();
        assertThat(run(purge).getSucceededFiles()).isEqualTo(5);
        jdbc.update("update file_metadata set archived_at = ? where source_connection_id = ? and relative_path = 'shots/early.mov'",
                Timestamp.from(Instant.now().minus(40, ChronoUnit.DAYS)), source.getId());

        var rule = new Rule(RECALL, bucket.getId(), source.getId()).folder("shots").categories(FileCategory.VIDEO).min(1_000L).ages(null, 30);
        var preview = policies.preview(new PolicyRequest.Preview(rule.build(), NIGHTLY, "UTC"));
        assertThat(preview.samples()).extracting(PolicyResponse.Sample::path).containsExactly("shots/a.mov");
        var recalled = run(create(rule).id());
        assertThat(recalled.getState()).as(recalled.getReason()).isEqualTo(State.COMPLETED);
        assertThat(root.resolve("shots/a.mov")).isRegularFile();
        for (String kept : List.of("shots/b.mov", "shots/c.txt", "shots/early.mov", "elsewhere/d.mov")) assertThat(root.resolve(kept)).isSymbolicLink();
        assertThat(s3.objects).hasSize(5);

        assertThat(run(create(rule.ages(30, null)).id()).getSucceededFiles()).isEqualTo(1);
        assertThat(root.resolve("shots/early.mov")).isRegularFile();

        Files.setLastModifiedTime(root.resolve("shots/a.mov"), OLD);
        assertThat(run(purge).getState()).isEqualTo(State.NO_MATCHES);
        assertThat(root.resolve("shots/a.mov")).isRegularFile();
        // Once it has been back for longer than the rule's age, it can go again.
        jdbc.update("update file_movements set recorded_at = ? where operation = 'RECALL' and target_path = 'shots/a.mov'",
                Timestamp.from(Instant.now().minus(200, ChronoUnit.DAYS)));
        assertThat(run(purge).getSucceededFiles()).isEqualTo(1);
    }

    @Test
    void skipsCopiedLinksInsteadOfFailingTheBatch() throws IOException {
        old("shots/a.mov", 3_000);
        old("shots/b.mov", 3_000);
        run(create(archive().mode(ArchiveMode.PURGE)).id());
        // A link that points to another link's ID, as a copied one does.
        jdbc.update("update file_metadata set symlink_target = ? where source_connection_id = ? and relative_path = 'shots/b.mov'",
                "koonj-ref://" + UUID.randomUUID(), source.getId());
        var run = run(create(new Rule(RECALL, bucket.getId(), source.getId()).folder("shots")).id());
        assertThat(run.getState()).as(run.getReason()).isEqualTo(State.COMPLETED);
        assertThat(run.getSucceededFiles()).isEqualTo(1);
        assertThat(root.resolve("shots/a.mov")).isRegularFile();
    }

    @Test
    void failsClearlyWhenAConnectionIsTurnedOffAndProtectsUsedConnections() throws IOException {
        old("file", 100);
        UUID policy = create(archive()).id();
        assertThatExceptionOfType(ResponseStatusException.class).isThrownBy(() -> connectionService.delete(bucket.getId()))
                .withMessageContaining("automation policy");
        source.setActive(false);
        connections.saveAndFlush(source);
        var run = run(policy);
        assertThat(run.getState()).isEqualTo(State.FAILED);
        assertThat(run.getReason()).contains("inactive");
        policies.delete(policy);
        assertThat(runs.findAll()).isEmpty();
    }

    @Test
    void refusesUnusableRules() {
        assertThatIllegalArgumentException().isThrownBy(() -> create(archive().ages(null, null))).withMessageContaining("unused");
        assertThatIllegalArgumentException().isThrownBy(() -> create(archive().ages(30, 60))).withMessageContaining("recalls only");
        assertThatIllegalArgumentException().isThrownBy(() -> create(archive().folder("../up")));
        assertThatIllegalArgumentException().isThrownBy(() -> create(new Rule(SCAN, source.getId(), bucket.getId())));
        assertThatIllegalArgumentException().isThrownBy(() -> create(new Rule(ARCHIVE, bucket.getId(), source.getId())));
        assertThatIllegalArgumentException().isThrownBy(() -> create(new Rule(RECALL, bucket.getId(), source.getId()).folder("/"))).withMessageContaining("folder");
        assertThatIllegalArgumentException().isThrownBy(() -> create(archive().notify(List.of(UUID.randomUUID()), PolicyEvent.FAILED)))
                .withMessageContaining("channels");
        assertThat(saved.count()).isZero();
    }

    @Test
    void enforcesPermissionsAndProjects() throws Exception {
        String admin = token("policy-admin", "KOONJ_ADMIN");
        UUID project = UUID.fromString(json.readTree(mvc.perform(post("/api/v1/projects/session").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get(0).get("id").asText());
        var mine = connection(ProviderType.LOCAL, root.toString(), project);
        var target = connection(ProviderType.MINIO, "archive", project);
        var copy = new PolicyRequest("Copy", false, new Rule(ARCHIVE, mine.getId(), target.getId()).ages(90, null).build(), NIGHTLY, "UTC");
        var purge = new PolicyRequest("Purge", false, new Rule(ARCHIVE, mine.getId(), target.getId()).ages(90, null).mode(ArchiveMode.PURGE).build(), NIGHTLY, "UTC");
        var channel = channel("Secret ops");
        UUID purging = UUID.fromString(json.readTree(http(post("/api/v1/policies"), purge, project).andExpect(status().isCreated())
                .andExpect(jsonPath("$.owner").value("Alex")).andReturn().getResponse().getContentAsString()).get("id").asText());
        http(get("/api/v1/policies/channels"), null, project).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '" + channel.getId() + "')].name").value("Secret ops"))
                .andExpect(content().string(not("hidden.example.test")));
        http(post("/api/v1/policies"), Map.of("name", "", "enabled", false), project).andExpect(status().isBadRequest());

        // Another project sees none of it, and cannot use its connections.
        ProjectScope.run(UUID.randomUUID(), () -> {
            assertThat(policies.list()).isEmpty();
            for (Runnable access : List.<Runnable>of(() -> policies.get(purging), () -> policies.run(purging), () -> policies.delete(purging),
                    () -> policies.setEnabled(purging, true), () -> policies.create(copy))) {
                assertThatExceptionOfType(ResponseStatusException.class).isThrownBy(access::run).withMessageContaining("404");
            }
        });

        var original = permissions.matrix().roles().stream().filter(role -> role.role().equals("KOONJ_OPERATOR")).findFirst().orElseThrow().permissions();
        token("policy-admin", "KOONJ_OPERATOR");
        try {
            http(get("/api/v1/policies"), null, project).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
            http(get("/api/v1/policies/runs"), null, project).andExpect(status().isOk());
            http(post("/api/v1/policies"), copy, project).andExpect(status().isForbidden());
            http(post("/api/v1/policies/preview"), new PolicyRequest.Preview(copy.definition(), NIGHTLY, "UTC"), project).andExpect(status().isForbidden());
            http(post("/api/v1/policies/{id}/enabled", purging), Map.of("enabled", false), project).andExpect(status().isForbidden());
            http(delete("/api/v1/policies/{id}", purging), null, project).andExpect(status().isForbidden());
            http(post("/api/v1/policies/runs/{id}/stop", UUID.randomUUID()), null, project).andExpect(status().isNotFound());

            var manager = EnumSet.copyOf(original);
            manager.add(Permission.POLICY_MANAGE);
            permissions.update("KOONJ_OPERATOR", manager);
            http(post("/api/v1/policies"), copy, project).andExpect(status().isCreated());
            http(post("/api/v1/policies"), purge, project).andExpect(status().isForbidden());
            http(put("/api/v1/policies/{id}", purging), copy, project).andExpect(status().isForbidden());
            http(post("/api/v1/policies/{id}/run", purging), null, project).andExpect(status().isForbidden());
            http(post("/api/v1/policies/{id}/enabled", purging), Map.of("enabled", true), project).andExpect(status().isForbidden());
            http(post("/api/v1/policies/{id}/enabled", purging), Map.of("enabled", false), project).andExpect(status().isOk());
        } finally {
            permissions.update("KOONJ_OPERATOR", original);
        }
        token("policy-admin", "KOONJ_VIEWER");
        http(get("/api/v1/policies"), null, project).andExpect(status().isForbidden());

        token("policy-admin", "KOONJ_ADMIN");
        var notifying = new PolicyRequest("Told", false, new Rule(ARCHIVE, mine.getId(), target.getId()).ages(90, null)
                .notify(List.of(channel.getId()), PolicyEvent.FAILED).build(), NIGHTLY, "UTC");
        http(post("/api/v1/policies"), notifying, project).andExpect(status().isCreated());
        http(post("/api/v1/notifications/rules"), Map.of("eventType", "POLICY_RUN", "thresholdConfig", Map.of(),
                "channelIds", List.of(channel.getId()), "enabled", true), project).andExpect(status().isBadRequest());
        http(delete("/api/v1/notifications/channels/{id}", channel.getId()), null, project).andExpect(status().isNoContent());
        assertThat(saved.findAll()).allSatisfy(policy -> assertThat(policy.getDefinition().channelIds()).isEmpty());
    }

    private static org.hamcrest.Matcher<String> not(String text) {
        return org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(text));
    }

    private org.springframework.test.web.servlet.ResultActions http(MockHttpServletRequestBuilder request, Object body, UUID project) throws Exception {
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body));
        return mvc.perform(request.header("Authorization", "Bearer policy-admin").header(ProjectScope.HEADER, project));
    }

    private String token(String subject, String role) {
        tokens.tokens.put(subject, Jwt.withTokenValue(subject).header("alg", "RS256").subject(subject).claim("name", "Alex")
                .claim("email_verified", true).claim("email", subject + "@example.test")
                .claim("realm_access", Map.of("roles", List.of(role))).build());
        return subject;
    }

    private List<NotificationOutbox> policyEvents() {
        return outbox.findAll().stream().filter(row -> row.getEvent().type() == NotificationEvent.Type.POLICY_RUN)
                .sorted(java.util.Comparator.comparing(NotificationOutbox::getCreatedAt)).toList();
    }

    private NotificationChannel channel(String name) {
        var channel = new NotificationChannel();
        channel.setName(name);
        channel.setType(NotificationChannel.Type.WEBHOOK);
        channel.setEnabled(true);
        channel.setConfig(new NotificationChannel.Config("https://hidden.example.test", Map.of(), null, List.of(), null, null, null, null, null, null, null, null));
        return channels.saveAndFlush(channel);
    }

    private PolicyResponse create(Rule rule) {
        return policies.create(new PolicyRequest("Nightly", true, rule.build(), NIGHTLY, "Europe/London"));
    }

    private void due(UUID policy, Instant when) {
        jdbc.update("update automation_policies set next_run_at = ? where id = ?", Timestamp.from(when), policy);
    }

    private PolicyRun run(UUID policy) {
        policies.run(policy);
        return finished(policy);
    }

    private PolicyRun latest(UUID policy) { return runs.findFirstByPolicyIdOrderByCreatedAtDesc(policy).orElseThrow(); }

    private PolicyRun finished(UUID policy) {
        await().pollInSameThread().pollInterval(Duration.ofMillis(20)).atMost(Duration.ofSeconds(60)).until(() -> {
            scheduler.check(Instant.now());
            return !latest(policy).getState().active();
        });
        return latest(policy);
    }

    private void completed(UUID job) {
        await().atMost(Duration.ofSeconds(10)).until(() -> jobs.findById(job).orElseThrow().getCompletedAt() != null);
        assertThat(jobs.findById(job).orElseThrow().getStatus()).isEqualTo(TransferJob.Status.COMPLETED);
    }

    private Path write(String path, int size) throws IOException {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        return Files.write(file, new byte[size]);
    }

    private void old(String path, int size) throws IOException { Files.setLastModifiedTime(write(path, size), OLD); }

    private Rule archive() { return new Rule(ARCHIVE, source.getId(), bucket.getId()).ages(90, null); }

    /** Builds a rule that ages files by modification, because these tests read and write them just now. */
    private static final class Rule {
        private final TransferJob.Operation operation;
        private final UUID from;
        private final UUID to;
        private String folder;
        private Set<FileCategory> categories;
        private Long min;
        private Integer minAge;
        private Integer maxAge;
        private ArchiveMode mode;
        private Boolean scanFirst;
        private Long maxFiles;
        private Long maxBytes;
        private List<UUID> channels;
        private Set<PolicyEvent> events;

        Rule(TransferJob.Operation operation, UUID from, UUID to) {
            this.operation = operation;
            this.from = from;
            this.to = to;
        }

        Rule folder(String value) { folder = value; return this; }
        Rule categories(FileCategory... values) { categories = Set.of(values); return this; }
        Rule min(Long value) { min = value; return this; }
        Rule ages(Integer least, Integer most) { minAge = least; maxAge = most; return this; }
        Rule mode(ArchiveMode value) { mode = value; return this; }
        Rule scanFirst(boolean value) { scanFirst = value; return this; }
        Rule limits(Long files, Long bytes) { maxFiles = files; maxBytes = bytes; return this; }
        Rule notify(List<UUID> ids, PolicyEvent... on) { channels = ids; events = Set.of(on); return this; }

        PolicyDefinition build() {
            return new PolicyDefinition(operation, from, to, folder, categories, min, null, minAge, maxAge, FileActivity.MODIFIED, mode, null,
                    scanFirst, maxFiles, maxBytes, channels, events);
        }
    }

    private StorageConnection connection(ProviderType provider, String location, UUID project) {
        var connection = new StorageConnection();
        connection.setProjectId(project);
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
