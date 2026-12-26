package uk.appsthatmatter.koonj.server.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import uk.appsthatmatter.koonj.server.entity.PolicyRun;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PolicyRunRepository extends JpaRepository<PolicyRun, UUID> {
    Optional<PolicyRun> findByIdAndProjectId(UUID id, UUID projectId);
    Page<PolicyRun> findByProjectId(UUID projectId, Pageable page);
    Page<PolicyRun> findByProjectIdAndPolicyId(UUID projectId, UUID policyId, Pageable page);
    Optional<PolicyRun> findFirstByPolicyIdOrderByCreatedAtDesc(UUID policyId);
    boolean existsByPolicyIdAndStateIn(UUID policyId, Collection<PolicyRun.State> states);
    void deleteByPolicyId(UUID policyId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from PolicyRun r where r.id = :id and r.projectId = :projectId")
    Optional<PolicyRun> lock(UUID id, UUID projectId);

    @Query("""
            select r from PolicyRun r where r.state in :states
                and r.projectId not in (select d.id from Project d where d.deletedAt is not null)
            order by r.createdAt
            """)
    List<PolicyRun> unfinished(Collection<PolicyRun.State> states);

    /** The newest run of each policy. */
    @Query("""
            select r from PolicyRun r where r.projectId = :projectId
                and r.createdAt = (select max(l.createdAt) from PolicyRun l where l.policyId = r.policyId)
            """)
    List<PolicyRun> latest(UUID projectId);
}
