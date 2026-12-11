package uk.appsthatmatter.koonj.server.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import uk.appsthatmatter.koonj.server.entity.ConnectorInstallation;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ConnectorInstallationRepository extends JpaRepository<ConnectorInstallation, UUID> {
    List<ConnectorInstallation> findByStatusOrderByConnectorIdAscInstalledAtDesc(ConnectorInstallation.Status status);

    List<ConnectorInstallation> findByConnectorIdAndStatus(String connectorId, ConnectorInstallation.Status status);

    Optional<ConnectorInstallation> findByConnectorIdAndVersion(String connectorId, String version);
}
