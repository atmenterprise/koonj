package uk.appsthatmatter.koonj.server.notification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import uk.appsthatmatter.koonj.notification.NotificationEvent;
import uk.appsthatmatter.koonj.notification.NotificationRuleRepository;
import uk.appsthatmatter.koonj.server.entity.Project;
import uk.appsthatmatter.koonj.server.entity.StaleSnapshot;
import uk.appsthatmatter.koonj.server.repository.ProjectRepository;
import uk.appsthatmatter.koonj.server.repository.StaleSnapshotRepository;
import uk.appsthatmatter.koonj.server.security.ProjectScope;
import uk.appsthatmatter.koonj.server.service.StorageInsightsService;

import java.util.LinkedHashMap;
import java.util.List;

import static uk.appsthatmatter.koonj.notification.NotificationEvent.Type.STALE_DATA;

/** Records each project's stale data for the Insights trend, and reports it to the alert rules. */
@Component
class StaleDataMonitor {
    private static final Logger LOG = LoggerFactory.getLogger(StaleDataMonitor.class);
    private static final int ALERT_DAYS = 180;
    private final ProjectRepository projects;
    private final StaleSnapshotRepository snapshots;
    private final StorageInsightsService insights;
    private final NotificationRuleRepository rules;
    private final NotificationOutboxWriter events;
    private final TransactionTemplate transaction;

    StaleDataMonitor(ProjectRepository projects, StaleSnapshotRepository snapshots, StorageInsightsService insights,
                     NotificationRuleRepository rules, NotificationOutboxWriter events, TransactionTemplate transaction) {
        this.projects = projects;
        this.snapshots = snapshots;
        this.insights = insights;
        this.rules = rules;
        this.events = events;
        this.transaction = transaction;
    }

    /** Runs several times a day. Each run replaces the day's snapshots. */
    @Scheduled(cron = "${koonj.insights.snapshot-cron}")
    void record() {
        for (var project : projects.findByDeletedAtIsNull()) {
            try {
                ProjectScope.run(project.getId(), () -> record(project));
            } catch (RuntimeException failure) {
                LOG.warn("Could not record stale data for project {}", project.getId(), failure);
            }
        }
    }

    private void record(Project project) {
        var rows = insights.snapshot();
        if (rows.isEmpty()) return;
        transaction.executeWithoutResult(status -> {
            // Every server runs this at the same time, so they take turns.
            projects.lock(project.getId()).orElseThrow();
            snapshots.deleteDay(project.getId(), rows.getFirst().getRecordedOn());
            snapshots.saveAll(rows);
        });
        if (rules.existsByEventTypeAndEnabledTrue(STALE_DATA)) alert(project, rows.stream()
                .filter(row -> row.getStaleDays() == ALERT_DAYS && !row.isModifiedOnly()).toList());
    }

    private void alert(Project project, List<StaleSnapshot> rows) {
        long staleBytes = rows.stream().mapToLong(StaleSnapshot::getStaleBytes).sum();
        if (staleBytes == 0) return;
        long sourceBytes = rows.stream().mapToLong(StaleSnapshot::getSourceBytes).sum();
        var details = new LinkedHashMap<String, Object>();
        details.put("project", project.getName());
        details.put("staleBytes", staleBytes);
        details.put("staleFiles", rows.stream().mapToLong(StaleSnapshot::getStaleFiles).sum());
        details.put("percentOfSourceData", Math.round(staleBytes * 100.0 / sourceBytes));
        details.put("unusedForDays", ALERT_DAYS);
        events.enqueue(new NotificationEvent(STALE_DATA, project.getId().toString(), null, null, "Koonj stale data alert", details));
    }
}
