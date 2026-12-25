package uk.appsthatmatter.koonj.server.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import uk.appsthatmatter.koonj.server.repository.ProjectRepository;
import uk.appsthatmatter.koonj.server.security.ProjectScope;

/** Notices connections that go offline or come back while nobody is signed in. */
@Component
class ConnectionHealthMonitor {
    private static final Logger LOG = LoggerFactory.getLogger(ConnectionHealthMonitor.class);
    private final ProjectRepository projects;
    private final CatalogSyncService sync;

    ConnectionHealthMonitor(ProjectRepository projects, CatalogSyncService sync) {
        this.projects = projects;
        this.sync = sync;
    }

    @Scheduled(cron = "${koonj.connections.check-cron}")
    void check() {
        for (var project : projects.findByDeletedAtIsNull()) {
            try {
                ProjectScope.run(project.getId(), sync::checkScheduled);
            } catch (RuntimeException failure) {
                LOG.warn("Could not check the connections of project {}", project.getId(), failure);
            }
        }
    }
}
