package uk.appsthatmatter.koonj.server.connectorruntime;

import org.springframework.stereotype.Component;
import uk.appsthatmatter.koonj.server.repository.ProjectConnectorRepository;

import java.util.UUID;

/** Which installed connectors each project may use. Built-in connectors are always enabled. */
@Component
public class ProjectConnectors {
    private final ProjectConnectorRepository settings;

    public ProjectConnectors(ProjectConnectorRepository settings) {
        this.settings = settings;
    }

    public boolean enabled(UUID project, String connectorId) {
        return settings.existsByProjectIdAndConnectorIdAndEnabledTrue(project, connectorId);
    }

}
