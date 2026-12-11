package uk.appsthatmatter.koonj.server.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import uk.appsthatmatter.koonj.server.entity.ConnectorBundleData;

import java.util.UUID;

public interface ConnectorBundleDataRepository extends JpaRepository<ConnectorBundleData, UUID> {}
