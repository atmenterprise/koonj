package uk.appsthatmatter.koonj.server.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Modifying;
import uk.appsthatmatter.koonj.server.entity.TransferJob;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TransferJobRepository extends JpaRepository<TransferJob, UUID> {
    String VISIBLE = "(j.automatic = true or j.ownerSubject = :owner"
            + " or (cast(:owner as string) is null and j.ownerSubject is null))";

    /** Jobs the owner started, and the ones that Koonj or a policy started for the project. */
    @Query("select j from TransferJob j where j.projectId = :projectId and " + VISIBLE)
    Page<TransferJob> visible(UUID projectId, String owner, Pageable page);
    Optional<TransferJob> findByIdAndProjectId(UUID id, UUID projectId);

    @Query("select j from TransferJob j where j.id = :id and j.projectId = :projectId and " + VISIBLE)
    Optional<TransferJob> visible(UUID id, UUID projectId, String owner);

    Optional<TransferJob> findFirstByProjectIdAndInteractiveFileIdAndStatusInOrderByCreatedAtDesc(
            UUID projectId, UUID fileId, Collection<TransferJob.Status> statuses);

    Optional<TransferJob> findFirstByProjectIdAndInteractiveFileIdOrderByCreatedAtDesc(UUID projectId, UUID fileId);

    long countByProjectIdAndWorkerAttemptIsNotNullAndPriorityLessThan(UUID projectId, int priority);

    long countByProjectIdAndWorkerAttemptIsNotNullAndPriorityGreaterThanEqual(UUID projectId, int priority);

    @Modifying
    @Query("update TransferJob j set j.workerHeartbeat = :now where j.workerInstance = :instance and j.workerAttempt in :attempts")
    int heartbeat(UUID instance, Collection<UUID> attempts, Instant now);

    @Query("select count(j) from TransferJob j where j.workerAttempt is not null and j.workerHeartbeat < :cutoff")
    long countStalled(Instant cutoff);

    long countByStatusAndDispatchGenerationIsNotNull(TransferJob.Status status);

    @Query("""
            select min(j.createdAt) from TransferJob j
            where j.status = uk.appsthatmatter.koonj.server.entity.TransferJob.Status.PENDING
              and j.dispatchGeneration is not null and j.recallReadyAt is null and j.heldUntil is null
            """)
    Instant oldestWaitingTransfer();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select j from TransferJob j where j.id = :id")
    Optional<TransferJob> lock(UUID id);

    List<TransferJob> findBySourceConnectionIdAndOperationAndStatusIn(UUID id, TransferJob.Operation operation,
                                                                     Collection<TransferJob.Status> statuses);

    boolean existsBySourceConnectionIdAndOperationAndStatusIn(UUID id, TransferJob.Operation operation,
                                                               Collection<TransferJob.Status> statuses);

    List<TransferJob> findByStatusAndOwnerSubjectIsNullAndAutomaticFalse(TransferJob.Status status);

    interface ScanHistory {
        UUID getConnectionId();
        /** When the last successful scan finished, or {@code null}. */
        Instant getCompletedAt();
        /** When the last scan that succeeded, or that a user stopped, was requested. */
        Instant getLastCreatedAt();
    }

    @Query("""
            select j.sourceConnectionId as connectionId, max(j.createdAt) as lastCreatedAt,
                max(case when j.status = uk.appsthatmatter.koonj.server.entity.TransferJob.Status.COMPLETED
                    then j.completedAt end) as completedAt
            from TransferJob j
            where j.projectId = :projectId and j.operation = uk.appsthatmatter.koonj.server.entity.TransferJob.Operation.SCAN
                and j.status in (uk.appsthatmatter.koonj.server.entity.TransferJob.Status.COMPLETED,
                    uk.appsthatmatter.koonj.server.entity.TransferJob.Status.STOPPED)
            group by j.sourceConnectionId
            """)
    List<ScanHistory> scanHistory(UUID projectId);

    @Query("""
            select distinct j.sourceConnectionId from TransferJob j
            where j.projectId = :projectId and j.operation = uk.appsthatmatter.koonj.server.entity.TransferJob.Operation.SCAN
                and j.status in (uk.appsthatmatter.koonj.server.entity.TransferJob.Status.PENDING,
                    uk.appsthatmatter.koonj.server.entity.TransferJob.Status.RUNNING)
            """)
    List<UUID> activeScanSources(UUID projectId);

    boolean existsBySourceConnectionIdAndOperationAndAutomaticTrueAndCreatedAtAfter(UUID connectionId, TransferJob.Operation operation,
                                                                               Instant after);

    List<TransferJob> findByProjectIdAndPolicyRunIdOrderByCreatedAtDesc(UUID projectId, UUID runId, Pageable page);

    @Query("select j.id from TransferJob j where j.status in :statuses")
    List<UUID> idsWithStatus(Collection<TransferJob.Status> statuses);

    @Modifying
    @Query("""
            update TransferJob j set j.status = :status, j.completedAt = :finished, j.details = :details, j.heldUntil = null
            where j.status in :active
            """)
    int finishInterrupted(TransferJob.Status status, Instant finished, String details,
                          Collection<TransferJob.Status> active);

    @Query("""
            select count(j) from TransferJob j
            where (j.sourceConnectionId = :connectionId or j.targetConnectionId = :connectionId)
            and j.status in :statuses
            """)
    long countActive(UUID connectionId, Collection<TransferJob.Status> statuses);
}
