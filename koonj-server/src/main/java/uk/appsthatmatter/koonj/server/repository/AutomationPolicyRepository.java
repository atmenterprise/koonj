package uk.appsthatmatter.koonj.server.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import uk.appsthatmatter.koonj.server.entity.AutomationPolicy;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AutomationPolicyRepository extends JpaRepository<AutomationPolicy, UUID> {
    List<AutomationPolicy> findByProjectIdOrderByNameAscIdAsc(UUID projectId);
    Optional<AutomationPolicy> findByIdAndProjectId(UUID id, UUID projectId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from AutomationPolicy p where p.id = :id and p.projectId = :projectId")
    Optional<AutomationPolicy> lock(UUID id, UUID projectId);

    @Query("""
            select p from AutomationPolicy p where p.enabled = true and p.nextRunAt <= :now
                and p.projectId not in (select d.id from Project d where d.deletedAt is not null)
            order by p.nextRunAt
            """)
    List<AutomationPolicy> due(Instant now);
}
