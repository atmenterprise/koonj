package uk.appsthatmatter.koonj.server.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import uk.appsthatmatter.koonj.server.entity.ProjectConnector;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProjectConnectorRepository extends JpaRepository<ProjectConnector, UUID> {
    List<ProjectConnector> findByProjectId(UUID projectId);

    Optional<ProjectConnector> findByProjectIdAndConnectorId(UUID projectId, String connectorId);

    boolean existsByProjectIdAndConnectorIdAndEnabledTrue(UUID projectId, String connectorId);
}
