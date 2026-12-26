package uk.appsthatmatter.koonj.server.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import uk.appsthatmatter.koonj.server.entity.TransferLimits;

import java.util.List;
import java.util.UUID;

public interface TransferLimitsRepository extends JpaRepository<TransferLimits, UUID> {
    List<TransferLimits> findByProjectId(UUID projectId);
}
