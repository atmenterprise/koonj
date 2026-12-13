package uk.appsthatmatter.koonj.server.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import uk.appsthatmatter.koonj.notification.NotificationDeliveryRepository;
import uk.appsthatmatter.koonj.notification.NotificationEvent;
import uk.appsthatmatter.koonj.notification.NotificationOutboxRepository;
import uk.appsthatmatter.koonj.server.entity.FileMetadata;
import uk.appsthatmatter.koonj.server.entity.Project;
import uk.appsthatmatter.koonj.server.entity.StaleSnapshot;
import uk.appsthatmatter.koonj.server.entity.StorageAuthMode;
import uk.appsthatmatter.koonj.server.entity.StorageConnection;
import uk.appsthatmatter.koonj.server.entity.StorageRole;
import uk.appsthatmatter.koonj.server.entity.TransferJob;
import uk.appsthatmatter.koonj.server.repository.FileMetadataRepository;
import uk.appsthatmatter.koonj.server.repository.ProjectRepository;
import uk.appsthatmatter.koonj.server.repository.StaleSnapshotRepository;
import uk.appsthatmatter.koonj.server.repository.StorageConnectionRepository;
import uk.appsthatmatter.koonj.server.security.ProjectScope;
import uk.appsthatmatter.koonj.server.service.FileActivity;
import uk.appsthatmatter.koonj.server.service.JobService;
import uk.appsthatmatter.koonj.server.service.StorageInsightsService;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static uk.appsthatmatter.koonj.notification.NotificationEvent.Type.LARGE_BATCH_COMPLETED;
import static uk.appsthatmatter.koonj.notification.NotificationEvent.Type.STALE_DATA;

@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:notifications;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa", "spring.datasource.password=", "spring.jpa.hibernate.ddl-auto=create-drop",
        "koonj.security.basic-auth.enabled=true", "koonj.security.basic-auth.username=legacy",
        "koonj.security.basic-auth.password=test-password", "koonj.security.basic-auth.role=KOONJ_ADMIN"
})
class NotificationIntegrationTest {
    private static final String BASE = "/api/v1/notifications";
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JobService jobs;
    @Autowired NotificationOutboxWriter writer;
    @Autowired NotificationOutboxRepository outbox;
    @Autowired NotificationDeliveryRepository deliveries;
    @Autowired TransactionTemplate transactions;
    @Autowired StaleDataMonitor staleData;
    @Autowired StaleSnapshotRepository snapshots;
    @Autowired StorageInsightsService insights;
    @Autowired ProjectRepository projects;
    @Autowired StorageConnectionRepository connections;
    @Autowired FileMetadataRepository files;

    @Test
    void basicAuthWritesRequireCsrfToken() throws Exception {
        String basic = "Basic " + HttpHeaders.encodeBasicAuth("legacy", "test-password", null);
        var write = post(BASE + "/channels").header("Authorization", basic)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(Map.of(
                        "name", "Legacy SMTP", "type", "EMAIL", "enabled", true, "smtpPassword", "write-only",
                        "adminRecipients", List.of("admin@example.test"))));
        mvc.perform(write).andExpect(status().isForbidden());

        var result = mvc.perform(get("/api/v1/csrf").header("Authorization", basic))
                .andExpect(status().isOk()).andReturn();
        var session = (MockHttpSession) result.getRequest().getSession(false);
        mvc.perform(get("/api/v1/csrf").session(session)).andExpect(status().isUnauthorized());
        var csrf = json.readTree(result.getResponse().getContentAsString());
        mvc.perform(write.session(session)
                        .header(csrf.get("headerName").asText(), csrf.get("token").asText()))
                .andExpect(status().isCreated());
    }

    @Test
    void testChannelAndJobWriteToOutboxWhileOnlyTheWorkerCreatesDeliveries() throws Exception {
        var created = mvc.perform(post(BASE + "/channels").header("Authorization", "Bearer admin")
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(Map.of(
                        "name", "SMTP", "type", "EMAIL", "enabled", true, "smtpPassword", "write-only",
                        "adminRecipients", List.of("admin@example.test")))))
                .andExpect(status().isCreated()).andReturn();
        var channel = json.readTree(created.getResponse().getContentAsString()).get("id").asText();
        mvc.perform(get(BASE + "/channels/" + channel).header("Authorization", "Bearer owner"))
                .andExpect(status().isForbidden());
        mvc.perform(get(BASE + "/channels/" + channel).header("Authorization", "Bearer admin"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.hasSmtpPassword").value(true))
                .andExpect(jsonPath("$.smtpPassword").doesNotHaveJsonPath());
        mvc.perform(get(BASE + "/preferences/me")).andExpect(status().isUnauthorized());
        mvc.perform(put(BASE + "/preferences/me").header("Authorization", "Bearer owner")
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"emailNotificationsEnabled":true,"mutedEventTypes":["LARGE_BATCH_COMPLETED"],"silencedUntil":null}
                        """)).andExpect(status().isOk()).andExpect(jsonPath("$.mutedEventTypes[0]").value("LARGE_BATCH_COMPLETED"));
        mvc.perform(post(BASE + "/channels/" + channel + "/test").header("Authorization", "Bearer admin"))
                .andExpect(status().isAccepted());
        assertThat(outbox.findAll()).anyMatch(row -> UUID.fromString(channel).equals(row.getTestChannelId()));

        var job = queuedBatch();
        jobs.execute(job, running -> {
            jobs.totals(running, 1, 16);
            jobs.progress(running, 16, null);
        }).get(5, TimeUnit.SECONDS);
        assertThat(outbox.findAll()).anyMatch(row -> row.getTestChannelId() == null
                && row.getEvent().key().equals(job.getId().toString())
                && row.getEvent().actorEmail().equals("owner@example.test"));
        assertThat(deliveries.count()).isZero();
    }

    @Test
    void outboxWriteRollsBackWithItsTransaction() {
        var event = new NotificationEvent(LARGE_BATCH_COMPLETED, UUID.randomUUID().toString(), null, null, "Test", Map.of());
        transactions.executeWithoutResult(tx -> {
            writer.enqueue(event);
            tx.setRollbackOnly();
        });
        assertThat(outbox.findAll()).noneMatch(row -> row.getEvent().key().equals(event.key()));
    }

    @Test
    void recordsADailyTrendPerProjectAndReportsStaleDataToItsRule() throws Exception {
        var project = projects.save(new Project(UUID.randomUUID(), "Films"));
        var source = connections.save(source(project.getId(), "Mount"));
        var emptied = connections.save(source(project.getId(), "Emptied"));
        file(source, "old.mov", 300, 400);
        file(source, "aging.mov", 100, 100);
        file(source, "new.mov", 600, 1);
        var deleted = projects.save(new Project(UUID.randomUUID(), "Deleted"));
        deleted.markDeleted();
        projects.save(deleted);
        var ignored = connections.save(source(deleted.getId(), "Mount"));

        staleData.record();
        assertThat(outbox.findAll()).noneMatch(row -> row.getEvent().type() == STALE_DATA);
        var channel = json.readTree(mvc.perform(post(BASE + "/channels").header("Authorization", "Bearer admin")
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"name":"Ops","type":"EMAIL","enabled":true,"adminRecipients":["admin@example.test"]}
                        """)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).get("id").asText();
        mvc.perform(post(BASE + "/rules").header("Authorization", "Bearer admin").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("eventType", "STALE_DATA", "thresholdConfig", Map.of("bytes", 200),
                        "channelIds", List.of(channel), "enabled", true)))).andExpect(status().isCreated());
        // A second run on the same day replaces the first.
        staleData.record();

        var mine = List.of(source.getId(), emptied.getId());
        var rows = snapshots.findAll().stream().filter(row -> mine.contains(row.getConnection().getId())).toList();
        assertThat(rows).hasSize(12);
        assertThat(snapshots.findAll()).noneMatch(row -> row.getConnection().getId().equals(ignored.getId()));
        var yesterday = new StaleSnapshot();
        yesterday.setConnection(source);
        yesterday.setRecordedOn(rows.getFirst().getRecordedOn().minusDays(1));
        yesterday.setStaleDays(180);
        yesterday.setStaleBytes(900);
        snapshots.save(yesterday);
        ProjectScope.run(project.getId(), () -> {
            assertThat(insights.trend(null, 180, FileActivity.ACTIVITY, 365)).extracting(point -> point.stale().sizeBytes())
                    .containsExactly(900L, 300L);
            assertThat(insights.trend(source.getId(), 90, FileActivity.MODIFIED, 365)).singleElement().satisfies(point -> {
                assertThat(point.stale().sizeBytes()).isEqualTo(400);
                assertThat(point.source().sizeBytes()).isEqualTo(1_000);
            });
            assertThat(insights.trend(emptied.getId(), 180, FileActivity.ACTIVITY, 365)).singleElement()
                    .satisfies(point -> assertThat(point.stale().fileCount()).isZero());
            assertThat(insights.trend(null, 120, FileActivity.ACTIVITY, 365)).isEmpty();
        });
        ProjectScope.run(ProjectScope.LEGACY, () -> assertThat(insights.trend(null, 180, FileActivity.ACTIVITY, 365)).isEmpty());

        var events = outbox.findAll().stream().map(row -> row.getEvent()).filter(event -> event.type() == STALE_DATA).toList();
        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.key()).isEqualTo(project.getId().toString());
            assertThat(event.number("staleBytes")).isEqualTo(300);
            assertThat(event.details()).containsEntry("project", "Films").containsEntry("percentOfSourceData", 30);
        });

        connections.delete(emptied);
        assertThat(snapshots.findAll()).noneMatch(row -> row.getConnection().getId().equals(emptied.getId()));
    }

    private static StorageConnection source(UUID project, String name) {
        var location = new StorageConnection();
        location.setAuthMode(StorageAuthMode.HOST_IDENTITY);
        location.setName(name);
        location.setProjectId(project);
        location.setConnectorId("local");
        location.setRole(StorageRole.SOURCE);
        location.setBasePathOrBucket("/unused");
        location.setActive(true);
        return location;
    }

    private void file(StorageConnection location, String path, long size, int days) {
        var entry = new FileMetadata();
        entry.setConnection(location);
        entry.setFileName(path);
        entry.setRelativePath(path);
        entry.setSizeBytes(size);
        entry.setLastModifiedAt(Instant.now().minus(days, ChronoUnit.DAYS));
        files.save(entry);
    }

    private TransferJob queuedBatch() {
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new JwtAuthenticationToken(token("owner")));
        SecurityContextHolder.setContext(context);
        try {
            return jobs.create(TransferJob.Operation.ARCHIVE, UUID.randomUUID(), UUID.randomUUID(), List.of("asset"));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static Jwt token(String value) {
        if (!List.of("admin", "owner").contains(value)) throw new BadJwtException("Unknown test user");
        return Jwt.withTokenValue(value).header("alg", "RS256").subject(value)
                .claim("realm_access", Map.of("roles", List.of(value.equals("admin") ? "KOONJ_ADMIN" : "KOONJ_OPERATOR")))
                .claim("email", value + "@example.test").claim("email_verified", true).build();
    }

    @TestConfiguration
    static class Fixtures {
        @Bean @Primary
        JwtDecoder testTokens() { return NotificationIntegrationTest::token; }
    }
}
